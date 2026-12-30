package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ArchiveBlocksTest {
    @TempDir lateinit var directory: Path
    private val start = Instant.parse("2026-11-22T00:00:00Z")
    private val day = start.toEpochMilli()
    private val clock = Clock.fixed(start, ZoneOffset.UTC)
    private val props get() = MarketProperties(candlePath = directory.toString())
    private val key = CandleObjectKey("BTCUSDT", day)

    @Test fun `retry after restart sends original bytes before publishing a correction as the next block`() {
        val memory = MemoryCandlePacks()
        val sent = mutableListOf<Pair<CandleObjectKey, ByteArray>>()
        val transport = object : CandleObjectStorage by memory {
            override fun put(key: CandleObjectKey, bytes: ByteArray): String {
                sent += key to bytes
                val checksum = memory.put(key, bytes)
                if (sent.size == 1) throw IOException("lost response")
                return checksum
            }
        }
        val tomorrow = Clock.offset(clock, java.time.Duration.ofDays(1))
        CandleStore(props, jacksonObjectMapper(), clock).use { store ->
            write(store, 1)
            val archive = DailyCandleArchive(store, transport, props, tomorrow) {}
            assertThatThrownBy { archive.run(tomorrow.millis()) {} }.hasMessage("lost response")
            write(store, 2)
        }
        CandleStore(props, jacksonObjectMapper(), tomorrow).use { store ->
            DailyCandleArchive(store, transport, props, tomorrow) {}.run(tomorrow.millis()) {}
            assertThat(sent.map { it.first.blockNo }).containsExactly(0L, 0L, 1L)
            assertThat(sent[0].second).isEqualTo(sent[1].second)
            assertThat(sent[1].second).isNotEqualTo(sent[2].second)
            val catalog = store.disk.view { store.packs(it, key.symbol, day, tomorrow.millis()) }
            assertThat(catalog.single().key.blockNo).isEqualTo(1L)
            assertThat(memory.read(catalog.single())).isEqualTo(sent.last().second)
            verifyExpiry(store, memory)
        }
    }

    @Test fun `daily history combines a legacy receipt and a sequential range using the persisted catalog`() {
        val later = Clock.offset(clock, java.time.Duration.ofDays(4))
        val memory = MemoryCandlePacks()
        val requests = mutableListOf<List<Long?>>()
        val transport = object : CandleObjectStorage by memory {
            override fun readRange(packs: List<CandlePack>): List<ByteArray?> {
                requests += packs.map { it.key.blockNo }
                return packs.map(memory::read)
            }
        }
        CandleStore(props, jacksonObjectMapper(), later).use { store ->
            repeat(4) { i ->
                val time = day + DAY_MILLIS * i
                val price = (i + 1).toBigDecimal()
                val bar = Bar(time, price, price, price, price, price, price)
                val block = if (i == 0) null else i - 1L
                val objectKey = CandleObjectKey(key.symbol, time, block)
                val checksum = memory.put(objectKey, DailyCandleCodec.encode(time, sequenceOf(bar)))
                val receipt = if (block == null) checksum else "$block:$checksum"
                store.disk.update { it.put("pack/${key.symbol}/${stamp(time)}", receipt.bytes()) }
            }
        }
        CandleStore(props, jacksonObjectMapper(), later).use { store ->
            val history = CandleHistory(store, transport, props, later)
            val candle = CandleKey(key.symbol, QuoteCurrency.USDT, Interval.DAY)
            val bars = history.page(CandleQuery(candle, later.millis(), 4))
            assertThat(bars.map { it.close.toInt() }).containsExactly(1, 2, 3, 4)
            assertThat(requests).isEqualTo(listOf(listOf(0L, 1L, 2L)))
        }
    }

    private fun verifyExpiry(store: CandleStore, storage: MemoryCandlePacks) {
        val blocks = ArchiveBlocks(store)
        val deleted = mutableListOf<Long>()
        val transport = object : CandleObjectStorage by storage {
            override fun delete(key: CandleObjectKey) {
                deleted += requireNotNull(key.blockNo)
                storage.delete(key)
                if (deleted.size == 1) throw IOException("delete reply lost")
            }
        }
        blocks.expireBefore(day, transport)
        assertThat(deleted).isEmpty()
        assertThatThrownBy { blocks.expireBefore(day + DAY_MILLIS, transport) }.hasMessage("delete reply lost")
        blocks.expireBefore(day + DAY_MILLIS, transport)
        assertThat(deleted).containsExactly(0L, 0L, 1L)
        assertThat(store.disk.view { store.packs(it, key.symbol, day, day + DAY_MILLIS) }).isEmpty()
    }

    private fun write(store: CandleStore, revision: Long) {
        val value = revision.toBigDecimal()
        val bar = Bar(day, value, value, value, value, value, value)
        val record = JournalRecord(RecordKind.CANDLE, key.symbol, bar, Source.REST, revision)
        BatchWriter(store, clock).commit(UUID.randomUUID(), listOf(JournalEntry(1, record)))
    }
}
