package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Testcontainers
class PreviousCandleImportTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
    }
    @TempDir lateinit var directory: Path

    @Test fun `previous volume is read once and further candles and cleanup only affect instance disk`() {
        val db = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(db).load().migrate()
        val jdbc = JdbcTemplate(db)
        val clock = Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC)
        val today = Interval.DAY.start(clock.millis())
        val yesterday = today - DAY_MILLIS
        jdbc.execute("CREATE TABLE candle_old PARTITION OF candle DEFAULT")
        jdbc.update("""INSERT INTO candle(symbol,currency,interval,open_time,open,high,low,close,volume,quote_volume)
            VALUES ('BTCUSDT','USDT','1s',?,75,75,75,75,1,75)""", yesterday)
        jdbc.execute("CREATE USER candle_reader PASSWORD 'fixture'")
        jdbc.execute("GRANT SELECT ON ALL TABLES IN SCHEMA public TO candle_reader")
        val props = MarketProperties(candlePath = directory.toString(), previousCandleUrl = postgres.jdbcUrl,
            previousCandleUser = "candle_reader", previousCandlePassword = "fixture")
        val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.SECOND)
        val archive = MemoryCandlePacks()
        val mapper = jacksonObjectMapper()
        CandleStore(props, mapper, clock).use { store ->
            assertThat(store.between(key, yesterday, today).single().close.toInt()).isEqualTo(75)
            val price = 100.toBigDecimal()
            val bar = Bar(today, price, price, price, price, price, price)
            BatchWriter(store, clock).commit(UUID.randomUUID(), listOf(JournalEntry(1,
                JournalRecord(RecordKind.CANDLE, key.symbol, bar, Source.WEBSOCKET, 1))))
            assertThat(DailyCandleArchive(store, archive, props, clock) {}.run(today) {}).isTrue()
            assertThat(store.between(key, yesterday, today)).isEmpty()
        }
        val unreachable = props.copy(previousCandleUrl = "jdbc:postgresql://127.0.0.1:1/unreachable")
        CandleStore(unreachable, mapper, clock).use { reopened ->
            assertThat(reopened.between(key, today, today + 1000).single().close.toInt()).isEqualTo(100)
        }
        assertThat(jdbc.queryForList("SELECT open_time FROM candle", Long::class.java)).containsExactly(yesterday)
    }
}
