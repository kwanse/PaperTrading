package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.*
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

data class ArchiveBoundary(val firstDay: Long, val localFrom: Long)

@Service
class CandleHistory(
    private val store: CandleStore,
    private val objects: CandleObjectStorage,
    private val properties: MarketProperties,
    private val clock: Clock,
) {
    @Transactional
    fun page(query: CandleQuery): List<Bar> {
        if (!properties.dailyArchive) return store.page(query)
        val cutoff = historyCutoff(query.key.currency, clock.instant())
        val boundary = store.archiveBoundary(lock = true)
        val interval = query.key.interval
        // A week stays local until its Sunday has also been published.
        val localFrom = interval.start(boundary.localFrom)
        val hot = store.page(query, maxOf(cutoff, localFrom))
        if (hot.size == query.limit) return hot

        val older = query.copy(before = minOf(query.before, localFrom), limit = query.limit - hot.size)
        if (older.before <= cutoff) return hot
        val remote = objects.page(older, cutoff)
        // Real history already on the disk when mock mode was enabled takes precedence.
        val legacyBefore = minOf(older.before, interval.start(boundary.firstDay))
        if (remote.size == older.limit && remote.first().time >= legacyBefore) return remote + hot
        val legacy = store.page(older.copy(before = legacyBefore), cutoff)
        val cold = (remote + legacy).associateBy { it.time }.values.sortedBy { it.time }.takeLast(older.limit)
        return cold + hot
    }
}
