package com.papertrading.storage

import com.papertrading.market.Interval
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.ConnectException
import java.net.http.HttpTimeoutException

/** Charts consume newest first. Fetch adjacent blocks in ascending order and keep only one batch. */
internal class ArchivePage(
    private val storage: CandleObjectStorage,
    private val packs: List<CandlePack>,
) {
    private var batchStart = 0
    private var batch = emptyList<ByteArray?>()
    private var retrySinglesUntil = 0

    fun read(index: Int, remainingBars: Int, interval: Interval): ByteArray? {
        if (index - batchStart in batch.indices) return batch[index - batchStart]
        val pack = packs[index]
        if (index < retrySinglesUntil || pack.key.blockNo == null) return storage.read(pack)
        val seconds = remainingBars.toLong() * interval.seconds
        val day = Interval.DAY.seconds
        val days = ((seconds + day - 1) / day).coerceIn(1, MAX_BATCH).toInt()
        val end = contiguousEnd(index, days)
        if (end == index + 1) return storage.read(pack)
        return try {
            batch = storage.readRange(packs.subList(index, end).asReversed()).asReversed()
            batchStart = index
            batch.first()
        } catch (failure: IOException) {
            if (failure is ConnectException || failure is HttpTimeoutException) throw failure
            logger.warn("캔들 범위 조회 실패, 개별 블록 재조회 {} {}", pack.key, failure.message)
            retrySinglesUntil = end
            storage.read(pack)
        }
    }

    private fun contiguousEnd(start: Int, days: Int): Int {
        val key = packs[start].key
        val first = requireNotNull(key.blockNo)
        var end = start + 1
        while (end < packs.size && end - start < days) {
            val next = packs[end].key
            if (next.symbol != key.symbol || next.blockNo != first - (end - start)) break
            end++
        }
        return end
    }

    private companion object {
        const val MAX_BATCH = 8L
        val logger = LoggerFactory.getLogger(ArchivePage::class.java)
    }
}
