package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class InstanceCandleDiskTest {
    @TempDir lateinit var directory: Path
    private val mapper = jacksonObjectMapper()
    private val midnight = Instant.parse("2026-11-23T00:00:00Z")
    private val time = midnight.toEpochMilli() - 1000
    private val props get() = MarketProperties(candlePath = directory.resolve("candles").toString(),
        journalPath = directory.resolve("journal").toString(), minFreeDiskBytes = 0)

    private fun record(symbol: String, price: Int): JournalRecord {
        val value = price.toBigDecimal()
        return JournalRecord(RecordKind.CANDLE, symbol, Bar(time, value, value, value, value, value, value),
            Source.WEBSOCKET, 1)
    }

    @Test fun `526 symbol journal survives midnight restart and upload reads the exact local values`() {
        val clock = Clock.fixed(midnight.plusSeconds(1), ZoneOffset.UTC)
        val symbols = (1..526).associate { "COIN${it}USDT" to it }
        val expected = symbols.entries.map { record(it.key, it.value) }
        val journals = Journals(props, mapper)
        try {
            journals.live.append(expected)
            // First boot with an old queue whose initial records were acknowledged by the previous backend.
            journals.live.acknowledge(1)
            CandleStore(props, mapper, clock, journals).use { store ->
                val writer = BatchWriter(store, clock, props)
                assertThat(writer.flush(journals.live)).isEqualTo(525)
                journals.live.append(listOf(expected.first()))
                writer.flush(journals.live)
            }
        } finally {
            journals.close()
        }
        CandleStore(props, mapper, clock).use { reopened ->
            val restored = mutableMapOf<String, Int>()
            val mock = MemoryCandlePacks()
            val transport = object : CandleObjectStorage by mock {
                override fun put(key: CandleObjectKey, bytes: ByteArray): String {
                    DailyCandleCodec.decode(key.day, bytes) { row ->
                        assertThat(row.time).isEqualTo(time)
                        restored[key.symbol] = row.close.intValueExact()
                    }
                    return mock.put(key, bytes)
                }
            }
            DailyCandleArchive(reopened, transport, props, clock) {}.run(midnight.toEpochMilli()) {}
            assertThat(restored).isEqualTo(symbols)
            assertThat(reopened.localFrom()).isEqualTo(midnight.toEpochMilli())
        }
    }
}
