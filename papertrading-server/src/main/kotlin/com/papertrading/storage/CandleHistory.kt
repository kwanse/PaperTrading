package com.papertrading.storage

import com.github.benmanes.caffeine.cache.Caffeine
import com.papertrading.MarketProperties
import com.papertrading.market.*
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.io.IOException
import java.net.ConnectException
import java.net.http.HttpTimeoutException
import java.time.Clock
import java.time.Duration

@Service
class CandleHistory(
    private val store: CandleStore,
    private val objects: CandleObjectStorage,
    private val properties: MarketProperties,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private data class PackInterval(val pack: CandlePack, val interval: Interval, val currency: QuoteCurrency)
    private val packedBars = Caffeine.newBuilder().maximumWeight(100_000)
        .weigher<PackInterval, List<Bar>> { _, bars -> maxOf(1, bars.size) }
        .expireAfterWrite(Duration.ofSeconds(30)).build<PackInterval, List<Bar>>()

    fun liveFrom(time: Long): Long = if (properties.dailyArchive) Interval.DAY.start(time) else 0

    fun page(query: CandleQuery): List<Bar> {
        if (!properties.dailyArchive) return store.page(query)
        return pageSince(query, historyCutoff(query.key.currency, clock.instant()), null)
    }

    fun livePage(query: CandleQuery): List<Bar> {
        if (!properties.dailyArchive) return store.page(query)
        val localStart = query.key.interval.start(store.localFrom())
        val cutoff = historyCutoff(query.key.currency, clock.instant())
        return pageSince(query, maxOf(cutoff, localStart))
    }

    fun children(key: CandleKey, start: Long, end: Long): List<Bar> {
        if (!properties.dailyArchive) return store.between(key, start, end)
        val limit = ((end - start) / (key.interval.seconds * 1000)).toInt()
        return pageSince(CandleQuery(key, end, limit), start)
    }

    private fun pageSince(query: CandleQuery, cutoff: Long,
        loadPack: ((PackInterval) -> List<Bar>)? = { key -> packedBars.get(key, ::readPack) }): List<Bar> {
        if (query.before <= cutoff) return emptyList()
        if (query.key.interval != Interval.WEEK) return readDays(query, cutoff, loadPack)
        val weekEnd = Interval.WEEK.start(query.before - 1) + 7 * DAY_MILLIS
        val daily = CandleQuery(query.key.copy(interval = Interval.DAY), weekEnd, query.limit * 7)
        return rollUp(readDays(daily, cutoff, loadPack), Interval.WEEK)
            .filter { it.time >= cutoff }.takeLast(query.limit)
    }

    private fun readDays(query: CandleQuery, cutoff: Long, loadPack: ((PackInterval) -> List<Bar>)?): List<Bar> {
        val today = liveFrom(clock.millis())
        val (local, packs) = store.disk.view { view ->
            val current = todayBars(view, query, today, maxOf(today, cutoff))
            val localFrom = maxOf(store.localFrom(view), cutoff)
            val remaining = query.limit - current.size
            val local = if (remaining > 0 && localFrom < today) {
                val previous = query.copy(before = minOf(query.before, today), limit = remaining)
                store.page(view, previous, localFrom) + current
            } else current
            val packs = if (local.size >= query.limit) emptyList() else store.packs(view, query.key.symbol,
                Interval.DAY.start(cutoff), minOf(query.before, today))
            local to packs
        }
        if (packs.isEmpty()) return local
        val result = ArrayDeque(local)
        val page = ArchivePage(objects, packs)
        for ((index, pack) in packs.withIndex()) {
            try {
                val key = PackInterval(pack, query.key.interval, query.key.currency)
                val remaining = query.limit - result.size
                val bars = loadPack?.invoke(key) ?: decode(key, page.read(index, remaining, key.interval))
                for (bar in bars.asReversed()) {
                    if (bar.time in cutoff until query.before) result.addFirst(bar)
                    if (result.size == query.limit) return result.toList()
                }
            } catch (failure: IOException) {
                logger.warn("과거 캔들 조회 실패 {}: {}", pack.key, failure.message)
                if (failure is ConnectException || failure is HttpTimeoutException) break
            }
        }
        return result.toList()
    }

    private fun readPack(key: PackInterval) = decode(key, objects.read(key.pack))

    private fun decode(key: PackInterval, bytes: ByteArray?): List<Bar> {
        if (bytes == null) return emptyList()
        val seconds = mutableListOf<Bar>()
        DailyCandleCodec.decode(key.pack.key.day, bytes, seconds::add)
        val bars = if (key.currency == QuoteCurrency.USDT) seconds
            else store.disk.view { LocalFxRates.convert(it, seconds) }
        return rollUp(bars, key.interval)
    }

    private fun todayBars(view: DiskView, query: CandleQuery, today: Long, cutoff: Long): List<Bar> {
        if (query.before <= cutoff) return emptyList()
        val stored = store.page(view, query, cutoff)
        val interval = query.key.interval
        if (interval == Interval.SECOND) return stored

        // A raw quarter can already be on disk while its higher intervals are still queued.
        val quarter = Interval.FIFTEEN_MINUTES
        val quarterKey = query.key.copy(interval = quarter)
        val end = minOf(clock.millis() + 1, interval.start(query.before - 1) + interval.seconds * 1000)
        val start = maxOf(today, interval.start(cutoff))
        val quarters = store.between(view, quarterKey, start, end).associateByTo(sortedMapOf()) { it.time }
        for (time in start until end step quarter.seconds * 1000) {
            if (view.get(workKey(quarterKey, time)) == null) continue
            val raw = store.between(view, quarterKey.copy(interval = Interval.SECOND),
                time, time + quarter.seconds * 1000)
            aggregate(raw, quarter)?.let { quarters[time] = it }
        }
        val byTime = stored.associateByTo(sortedMapOf()) { it.time }
        for (bar in rollUp(quarters.values.toList(), interval)) {
            val previous = byTime[bar.time]
            if (bar.time >= cutoff && (previous == null || previous.samples <= bar.samples)) byTime[bar.time] = bar
        }
        return byTime.values.toList().takeLast(query.limit)
    }

    private fun rollUp(bars: List<Bar>, interval: Interval): List<Bar> {
        if (interval == Interval.SECOND) return bars
        return bars.groupBy { interval.start(it.time) }.values.mapNotNull { aggregate(it, interval) }
    }
}
