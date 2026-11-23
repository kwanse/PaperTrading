package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.*
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BatchWriterTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
    }
    @TempDir lateinit var directory: Path
    private val clock = Clock.fixed(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var store: CandleStore
    private lateinit var writer: BatchWriter
    private lateinit var materializer: Materializer
    private val time = Instant.parse("2026-11-22T11:59:55Z").toEpochMilli()

    @BeforeAll fun initialize() {
        val source = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(source).load().migrate()
        store = CandleStore(JdbcTemplate(source), TransactionTemplate(DataSourceTransactionManager(source)),
            MarketProperties(), clock)
        store.initialize()
        writer = BatchWriter(store, clock)
        materializer = Materializer(store, clock)
    }

    @AfterAll fun close() { store.close() }

    @BeforeEach fun clean() {
        store.jdbc.execute("TRUNCATE candle,fx_rate,fx_coverage,dirty_bucket,ingest_checkpoint,recovery_cursor")
    }

    private fun record(volume: Int = 2) = JournalRecord(
        RecordKind.CANDLE, "BTCUSDT", Bar(time, 100.toBigDecimal(), 110.toBigDecimal(),
            90.toBigDecimal(), 105.toBigDecimal(), volume.toBigDecimal(), (volume * 105).toBigDecimal()),
        Source.REST, revision = volume.toLong(),
    )

    @Test fun `replay after database commit before acknowledgement does not add volume twice`() {
        DurableJournal(directory, jacksonObjectMapper(), JournalLimits(100, 0)).use { journal ->
            journal.append(listOf(record()))
            writer.commit(journal.producer, journal.read(10))
            writer.flush(journal)
            while (materializer.next()) { /* Drain deterministic work without starting a server. */ }
            val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.FIFTEEN_MINUTES)
            assertThat(store.page(CandleQuery(key, clock.millis())).single().volume)
                .isEqualByComparingTo("2")
            assertThat(journal.pending()).isZero()
        }
    }

    @Test fun `failed transaction keeps raw data checkpoint and queue consistent`() {
        DurableJournal(directory, jacksonObjectMapper(), JournalLimits(100, 0)).use { journal ->
            journal.append(listOf(record(), JournalRecord(RecordKind.FX, time = time, rate = (-1).toBigDecimal())))
            assertThatThrownBy { writer.flush(journal) }.isInstanceOf(Exception::class.java)
            assertThat(store.jdbc.queryForObject("SELECT count(*) FROM candle", Long::class.java)).isZero()
            assertThat(store.jdbc.queryForObject("SELECT count(*) FROM ingest_checkpoint", Long::class.java)).isZero()
            assertThat(journal.pending()).isEqualTo(2)
        }
    }

    @Test fun `late correction overwrites absolute values and rebuilds parent candles`() {
        DurableJournal(directory, jacksonObjectMapper(), JournalLimits(100, 0)).use { journal ->
            journal.append(listOf(record()))
            writer.flush(journal)
            while (materializer.next()) { }
            journal.append(listOf(record(3)))
            writer.flush(journal)
            while (materializer.next()) { }
            val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.WEEK)
            assertThat(store.page(CandleQuery(key, clock.millis())).single().volume)
                .isEqualByComparingTo("3")
        }
    }

    @Test fun `unverified FX gap cannot create won candles`() {
        DurableJournal(directory, jacksonObjectMapper(), JournalLimits(100, 0)).use { journal ->
            journal.append(listOf(record(), JournalRecord(RecordKind.FX, time = time - 1000,
                rate = 1400.toBigDecimal())))
            writer.flush(journal)
            while (materializer.next()) { }
            val key = CandleKey("BTCUSDT", QuoteCurrency.KRW, Interval.SECOND)
            assertThat(store.page(CandleQuery(key, clock.millis()))).isEmpty()
            journal.append(listOf(JournalRecord(RecordKind.COVERAGE,
                coverage = Coverage("fx:recent", time - 1000, time + 1000, time + 1000))))
            writer.flush(journal)
            while (materializer.next()) { }
            assertThat(store.page(CandleQuery(key, clock.millis())).single().close)
                .isEqualByComparingTo("147000")
        }
    }

    @Test fun `older archive cannot overwrite REST confirmed prices`() {
        DurableJournal(directory, jacksonObjectMapper(), JournalLimits(100, 0)).use { journal ->
            journal.append(listOf(record(3)))
            writer.flush(journal)
            journal.append(listOf(record(8).copy(source = Source.ARCHIVE, revision = 99999)))
            writer.flush(journal)
            while (materializer.next()) { }
            val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.SECOND)
            assertThat(store.page(CandleQuery(key, clock.millis())).single().volume)
                .isEqualByComparingTo("3")
        }
    }

    @Test fun `FX correction rebuilds existing won prices without changing base quantity`() {
        DurableJournal(directory, jacksonObjectMapper(), JournalLimits(100, 0)).use { journal ->
            val fx = JournalRecord(RecordKind.FX, time = time - 1000, rate = 1400.toBigDecimal(), revision = 1)
            journal.append(listOf(record(), fx, JournalRecord(RecordKind.COVERAGE,
                coverage = Coverage("fx:recent", time - 1000, time + 1000, time + 1000))))
            writer.flush(journal)
            while (materializer.next()) { }
            journal.append(listOf(fx.copy(rate = 1500.toBigDecimal(), revision = 2)))
            writer.flush(journal)
            while (materializer.next()) { }
            val key = CandleKey("BTCUSDT", QuoteCurrency.KRW, Interval.SECOND)
            val result = store.page(CandleQuery(key, clock.millis())).single()
            assertThat(result.close).isEqualByComparingTo("157500")
            assertThat(result.volume).isEqualByComparingTo("2")
        }
    }
}
