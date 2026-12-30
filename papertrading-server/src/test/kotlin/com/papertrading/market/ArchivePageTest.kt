package com.papertrading.market

import com.papertrading.MarketProperties
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.http.HttpClient
import java.nio.ByteBuffer

class ArchivePageTest {
    private val requested = mutableListOf<List<Long?>>()
    private val objects = object : CandleObjectStorage by MemoryCandlePacks() {
        override fun read(pack: CandlePack): ByteArray {
            requested += listOf(pack.key.blockNo)
            return pack.key.day.toString().bytes()
        }

        override fun readRange(packs: List<CandlePack>): List<ByteArray> {
            requested += packs.map { it.key.blockNo }
            return packs.map { it.key.day.toString().bytes() }
        }
    }

    private fun pack(number: Long?) = CandlePack(CandleObjectKey("BTCUSDT", number ?: 0, number), "checksum")

    @Test fun `ascending requests answer newest first without crossing holes or legacy keys`() {
        val packs = listOf(8L, 7L, 6L, 4L, 3L, null).map(::pack)
        val page = ArchivePage(objects, packs)
        val days = packs.indices.map { page.read(it, 6 - it, Interval.DAY)!!.text() }
        assertThat(days).containsExactly("8", "7", "6", "4", "3", "0")
        assertThat(requested).isEqualTo(listOf(listOf(6L, 7L, 8L), listOf(3L, 4L), listOf(null)))
    }

    @Test fun `intraday queries request only one block and long queries use bounded batches`() {
        val packs = (20L downTo 1L).map(::pack)
        ArchivePage(objects, packs).read(0, 300, Interval.SECOND)
        ArchivePage(objects, packs).read(0, 300, Interval.DAY)
        assertThat(requested).isEqualTo(listOf(listOf(20L), (13L..20L).toList()))
    }

    @Test fun `a missing range still permits reading its available days individually`() {
        val partial = object : CandleObjectStorage by objects {
            override fun readRange(packs: List<CandlePack>): List<ByteArray> = throw IOException("404")
            override fun read(pack: CandlePack) = if (pack.key.blockNo == 2L) null else objects.read(pack)
        }
        val page = ArchivePage(partial, listOf(3L, 2L, 1L).map(::pack))
        assertThat(page.read(0, 3, Interval.DAY)!!.text()).isEqualTo("3")
        assertThat(page.read(1, 2, Interval.DAY)).isNull()
        assertThat(page.read(2, 1, Interval.DAY)!!.text()).isEqualTo("1")
    }

    @Test fun `range decoder checks framing and each individual checksum`() {
        val payloads = listOf(byteArrayOf(1), byteArrayOf(2, 3))
        val packs = payloads.mapIndexed { i, bytes -> pack(i.toLong()).copy(checksum = sha256(bytes)) }
        val body = ByteBuffer.allocate(11).putInt(1).putInt(2).put(payloads[0]).put(payloads[1]).array()
        HttpClient.newHttpClient().use { http ->
            val client = PackCandleObjectStorage(MarketProperties(), http)
            val decoded = client.decodeRange(packs, body)
            assertThat(decoded[0]).isEqualTo(payloads[0])
            assertThat(decoded[1]).isEqualTo(payloads[1])
            for (invalid in listOf(body.copyOf(7), body.copyOf(10), body + 0, body.clone().also { it[0] = -1 },
                body.clone().also { it[10] = 9 })) {
                assertThatThrownBy { client.decodeRange(packs, invalid) }.isInstanceOf(IOException::class.java)
            }
        }
    }
}
