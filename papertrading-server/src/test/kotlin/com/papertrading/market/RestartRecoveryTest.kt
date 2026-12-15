package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.exchange.ExchangeRest
import com.papertrading.exchange.MarketCatalog
import com.papertrading.exchange.RecoveryJobs
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class RestartRecoveryTest {
    @TempDir lateinit var directory: Path
    private val day = Instant.parse("2026-11-22T00:00:00Z").toEpochMilli()
    private val btc = "BTCUSDT"
    private val eth = "ETHUSDT"
    private val key = CandleKey(btc, QuoteCurrency.USDT, Interval.SECOND)
    private val source = mutableListOf<Bar>()
    private val requests = mutableListOf<LongRange>()
    private val packs = MemoryCandlePacks()
    private var unavailable = false
    private val rest = Mockito.mock(ExchangeRest::class.java) { call ->
        check(call.method.name == "candles")
        val range = call.getArgument<LongRange>(1)
        requests += range
        check(!unavailable) { "거래소 연결 실패" }
        source.filter { it.time in range }
    }

    @Test fun `several hours on the same day are recovered from the last verified second`() {
        val hour = 3_600_000L
        val stopped = day + hour
        val now = stopped + 3 * hour
        val observed = bar(stopped)
        Running(stopped).use { server ->
            server.seed(btc, stopped, observed)
        }
        source += listOf(bar(stopped + 1000), bar(stopped + hour), bar(now - 3000))
        Running(now).use { server ->
            server.catchUp(now - 2000)
            assertThat(requests.first().first).isEqualTo(stopped + 1000)
            assertThat(requests.last().last).isLessThan(now - 2000)
            assertThat(server.history.page(CandleQuery(key, now))).containsExactlyElementsOf(listOf(observed) + source)
            val calls = requests.size
            server.recovery.historicalCandles()
            assertThat(requests).hasSize(calls)
        }
    }

    @Test fun `offline days resume across a second restart and publish only after every symbol commits`() {
        val midnight = day + DAY_MILLIS
        val today = midnight + 3 * DAY_MILLIS
        val now = today + 6000
        val symbols = listOf(btc, eth)
        source += listOf(
            bar(midnight - 1000), bar(midnight + 5000), bar(midnight + 6000),
            bar(midnight + DAY_MILLIS), bar(today - 1000), bar(today),
        )
        Running(midnight - 2000, symbols).use { server ->
            symbols.forEach { server.seed(it, midnight - 1000) }
        }
        Running(now, symbols).use { server ->
            unavailable = true
            server.recovery.historicalCandles()
            assertThat(server.recovery.error).isNotNull()
            unavailable = false
            server.recovery.historicalCandles()
            server.writer.flush(server.journals.history)
            server.recovery.historicalCandles()
            // One symbol is still in the journal when the process stops again.
            server.archive()
            assertThat(server.store.localFrom()).isEqualTo(day)
            assertThat(server.journals.history.pending()).isPositive()
        }
        Running(now, symbols).use { server ->
            server.writer.flush(server.journals.history)
            assertThat(server.recovery.archiveBefore()).isEqualTo(midnight)
            requests.clear()
            server.catchUp(now - 2000)
            assertThat(requests.all { it.first >= midnight }).isTrue()
            val query = CandleQuery(key, now)
            assertThat(server.history.page(query)).containsExactlyElementsOf(source)
            assertThat(server.history.livePage(query)).containsExactlyElementsOf(source)
            server.archive()
            assertThat(server.store.localFrom()).isEqualTo(today)
            assertThat(server.history.page(query)).containsExactlyElementsOf(source)
            val daily = server.history.page(query.copy(key = key.copy(interval = Interval.DAY)))
            assertThat(daily.map { it.samples }).containsExactly(1L, 2L, 1L, 1L, 1L)
        }
    }

    private inner class Running(now: Long, symbols: List<String> = listOf(btc)) : AutoCloseable {
        private val clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC)
        private val properties = MarketProperties(
            symbols = symbols, candlePath = directory.resolve("candles").toString(),
            journalPath = directory.resolve("journal").toString(), minFreeDiskBytes = 0,
        )
        private val mapper = jacksonObjectMapper()
        val journals = Journals(properties, mapper)
        val store = CandleStore(properties, mapper, clock, journals)
        val writer = BatchWriter(store, clock, properties)
        val history = CandleHistory(store, packs, properties, clock)
        private val catalog = MarketCatalog(properties, rest, store, clock)
        val recovery = RecoveryJobs(properties, catalog, rest, store, journals, clock)

        fun seed(symbol: String, through: Long, observed: Bar? = null) {
            val cursor = Coverage("day:$symbol:2026-11-22", day, through, through)
            val records = listOfNotNull(
                observed?.let { JournalRecord(RecordKind.CANDLE, symbol, it, Source.WEBSOCKET) },
                JournalRecord(RecordKind.COVERAGE, coverage = cursor),
            )
            journals.live.append(records)
            writer.flush(journals.live)
        }

        fun catchUp(end: Long) {
            repeat(600) {
                if (recovery.archiveBefore() >= end) return
                recovery.historicalCandles()
                writer.flush(journals.history)
            }
            error("복구 커서가 목표 시각까지 도달하지 못했습니다")
        }

        fun archive() = DailyCandleArchive(store, packs, properties, clock) {}.run(recovery.archiveBefore()) {
            writer.flush(journals.history)
        }

        override fun close() {
            store.close()
            journals.close()
        }
    }

    private fun bar(time: Long) = Bar(time, 1.toBigDecimal(), 2.toBigDecimal(), 1.toBigDecimal(),
        2.toBigDecimal(), 3.toBigDecimal(), 6.toBigDecimal())
}
