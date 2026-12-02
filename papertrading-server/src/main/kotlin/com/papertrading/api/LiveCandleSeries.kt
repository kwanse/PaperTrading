package com.papertrading.api

import com.github.benmanes.caffeine.cache.Caffeine
import com.papertrading.market.*
import com.papertrading.storage.CandleHistory
import java.time.Clock
import java.time.Duration
import java.time.Instant

internal class LiveCandleSeries(
    private val history: CandleHistory,
    private val live: LiveMarket,
    private val clock: Clock,
) {
    // Cache disk reads only. Trades received between two publishes must appear in the next frame.
    private val pages = diskCache().build<DirtyBucket, List<Bar>>()
    private val buckets = diskCache().build<DirtyBucket, List<Bar>>()

    private fun diskCache() = Caffeine.newBuilder().maximumSize(512).expireAfterWrite(Duration.ofMillis(750))

    fun invalidate() {
        pages.invalidateAll()
        buckets.invalidateAll()
    }

    fun recent(key: CandleKey, seconds: List<Bar>, rate: Rate?, now: Instant = clock.instant()): List<Bar> {
        val liveFrom = history.liveFrom(now.toEpochMilli())
        val page = pages.get(DirtyBucket(key, liveFrom)) { history.livePage(CandleQuery(key, now.toEpochMilli() + 1)) }
        val cutoff = historyCutoff(key.currency, now)
        val visibleFrom = if (page.size == 300) maxOf(page.first().time, cutoff) else cutoff
        val tail = if (key.interval == Interval.SECOND) seconds.takeLast(300) else seconds
        var updates = tail.filter { it.time >= liveFrom && key.interval.start(it.time) >= visibleFrom }
        if (key.currency == QuoteCurrency.KRW) {
            val currentSecond = Interval.SECOND.start(now.toEpochMilli())
            updates = updates.mapNotNull { convertSecond(it, currentSecond, rate) }
        }

        for (interval in Interval.entries.drop(1).take(key.interval.ordinal)) {
            updates = rollUp(key.copy(interval = interval), updates, now.toEpochMilli())
        }
        return merge(key.interval, page, updates).filter { it.time >= cutoff }.sortedBy { it.time }.takeLast(300)
    }

    private fun convertSecond(bar: Bar, currentSecond: Long, rate: Rate?): Bar? {
        val openingRate = live.rateBefore(bar.time)
        if (bar.complete || bar.time != currentSecond || rate == null) {
            return openingRate?.let { bar.convert(it).copy(complete = false) }
        }
        val quoted = bar.convert(rate.price)
        val open = bar.open * (openingRate ?: rate.price)
        return quoted.copy(open = open, high = maxOf(open, quoted.high), low = minOf(open, quoted.low))
    }

    private fun rollUp(key: CandleKey, updates: List<Bar>, now: Long): List<Bar> {
        val byStart = updates.groupBy { key.interval.start(it.time) }
        val starts = byStart.keys + key.interval.start(now)
        val child = key.copy(interval = key.interval.child())
        return starts.mapNotNull { start ->
            val stored = buckets.get(DirtyBucket(child, start)) {
                history.children(child, start, start + key.interval.seconds * 1000)
            }
            aggregate(merge(child.interval, stored, byStart[start].orEmpty()), key.interval)
        }
    }

    private fun merge(interval: Interval, stored: List<Bar>, updates: List<Bar>): List<Bar> {
        val bars = stored.associateBy { it.time }.toMutableMap()
        for (bar in updates) {
            val previous = bars[bar.time]
            val newerAggregate = interval != Interval.SECOND && previous != null &&
                !previous.complete && bar.samples >= previous.samples
            if (previous == null || newerAggregate) {
                bars[bar.time] = bar
            }
        }
        return bars.values.toList()
    }
}
