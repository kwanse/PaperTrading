package com.papertrading.market

import com.papertrading.MarketProperties
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class DailyCandleArchiveTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: java.nio.file.Path

    @Test fun `verified day switches as a unit and interrupted uploads resume across midnight`() {
        val day = Instant.parse("2026-11-22T00:00:00Z").toEpochMilli()
        val midnight = day + DAY_MILLIS
        val oldClock = Clock.fixed(Instant.ofEpochMilli(midnight - 1000), ZoneOffset.UTC)
        val newClock = Clock.offset(oldClock, java.time.Duration.ofSeconds(3))
        val props = MarketProperties(candlePath = directory.resolve("candles").toString())
        val mapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
        var store = CandleStore(props, mapper, oldClock)
        try {
            val mock = MockCandleObjectStorage()
            var history = CandleHistory(store, mock, props, newClock)
            val past = CandleQuery(CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.SECOND), midnight, 1)
            val today = past.copy(before = midnight + 1000, limit = 2)
            val writer = BatchWriter(store, newClock)
            fun write(symbol: String, time: Long, price: Int, revision: Long) {
                val value = price.toBigDecimal()
                val bar = Bar(time, value, value, value, value, value, value)
                val record = JournalRecord(RecordKind.CANDLE, symbol, bar, Source.REST, revision)
                writer.commit(UUID.randomUUID(), listOf(JournalEntry(1L, record)))
            }
            write("BTCUSDT", midnight - 1000, 90, 1)
            write("ETHUSDT", midnight - 1000, 80, 1)
            write("BTCUSDT", midnight, 100, 1)

            var interrupt = true
            val received = mutableListOf<Pair<String, Int>>()
            val transport = object : CandleObjectStorage by mock {
                override fun put(key: CandleObjectKey, bytes: ByteArray): String {
                    assertThat(key.day).isEqualTo(day)
                    assertThat(history.page(past).single().close).isGreaterThan(1.toBigDecimal())
                    DailyCandleCodec.decode(day, bytes) { received += key.symbol to it.close.intValueExact() }
                    if (key.symbol == "ETHUSDT" && interrupt) return "incomplete"
                    return mock.put(key, bytes)
                }
            }
            val archive = DailyCandleArchive(store, transport, props, newClock) {}
            assertThatThrownBy { archive.run {} }.hasMessageContaining("체크섬")
            assertThat(history.page(past).single().close).isEqualByComparingTo("90")
            store.close()
            store = CandleStore(props, mapper, newClock)
            history = CandleHistory(store, mock, props, newClock)
            assertThat(history.page(past).single().close).isEqualByComparingTo("90")
            interrupt = false
            val resumed = DailyCandleArchive(store, transport, props, newClock) {}
            assertThat(resumed.run {}).isFalse() // Aggregation still owns the local rows.
            assertThat(received).containsExactly("BTCUSDT" to 90, "ETHUSDT" to 80, "ETHUSDT" to 80)
            val mixed = history.page(today)
            assertThat(mixed.map { it.time }).containsExactly(midnight - 1000, midnight)
            assertThat(mixed.map { it.close.toInt() }).containsExactly(1, 100)

            val materializer = Materializer(store, newClock)
            while (materializer.next()) { }
            assertThat(resumed.run {}).isTrue()
            assertThat(store.between(past.key, day, midnight)).isEmpty()
            assertThat(store.between(past.key, midnight, midnight + 1000)).hasSize(1)
            assertThat(received).hasSize(3)
            assertThat(history.page(past.copy(before = midnight - 1000)).single().time)
                .isEqualTo(midnight - 2000)

            // Replay a correction while the next day's first upload is in flight.
            val nextClock = Clock.offset(newClock, java.time.Duration.ofDays(1))
            val nextWriter = BatchWriter(store, nextClock)
            val attempts = mutableListOf<Int>()
            val correctingTransport = object : CandleObjectStorage by mock {
                override fun put(key: CandleObjectKey, bytes: ByteArray): String {
                    DailyCandleCodec.decode(key.day, bytes) { attempts += it.close.intValueExact() }
                    if (attempts.size == 1) {
                        val value = 150.toBigDecimal()
                        val bar = Bar(midnight, value, value, value, value, value, value)
                        val correction = JournalRecord(RecordKind.CANDLE, key.symbol, bar, Source.REST, 2)
                        nextWriter.commit(UUID.randomUUID(), listOf(JournalEntry(1, correction)))
                    }
                    return mock.put(key, bytes)
                }
            }
            DailyCandleArchive(store, correctingTransport, props, nextClock) {}.run {}
            assertThat(attempts).containsExactly(100, 150)
        } finally {
            store.close()
        }
    }
}
