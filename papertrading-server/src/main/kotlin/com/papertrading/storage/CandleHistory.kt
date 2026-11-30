package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.*
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class CandleHistory(
    private val store: CandleStore,
    private val objects: CandleObjectStorage,
    private val properties: MarketProperties,
    private val clock: Clock,
) {
    fun page(query: CandleQuery): List<Bar> {
        if (!properties.dailyArchive) return store.page(query)
        val cutoff = historyCutoff(query.key.currency, clock.instant())
        val (boundary, local) = store.disk.view { view ->
            val from = query.key.interval.start(store.localFrom(view))
            from to store.page(view, query, maxOf(cutoff, from))
        }
        if (local.size == query.limit) return local
        val older = query.copy(before = minOf(query.before, boundary), limit = query.limit - local.size)
        return objects.page(older, cutoff) + local
    }
}
