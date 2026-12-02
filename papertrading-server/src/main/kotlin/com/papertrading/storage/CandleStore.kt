package com.papertrading.storage

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.market.*
import jakarta.annotation.PreDestroy
import org.springframework.stereotype.Repository
import java.nio.file.Path
import java.time.Clock

internal data class DiskCandle(val bar: Bar, val rank: Int = 0, val revision: Long = 0)
internal data class PendingObject(val key: CandleObjectKey, val revision: Long)

@Repository
class CandleStore(
    private val properties: MarketProperties,
    private val mapper: ObjectMapper,
    private val clock: Clock,
    journals: Journals? = null,
) : AutoCloseable {
    internal val disk = InstanceDisk(Path.of(properties.candlePath))

    init {
        try {
            if (disk.view { it.get("local-from") } == null) {
                val pending = journals?.let { listOfNotNull(it.live.firstCandleDay(), it.history.firstCandleDay()) }
                val from = minOf(Interval.DAY.start(clock.millis()), pending?.minOrNull() ?: Long.MAX_VALUE)
                disk.update { tx ->
                    tx.put("local-from", from.toString().bytes())
                    tx.put("cleanup-from", from.toString().bytes())
                }
            }
            PreviousCandleImport(this, properties, clock).run()
        } catch (failure: Throwable) {
            disk.close()
            throw failure
        }
    }

    internal fun localFrom(view: DiskView) = view.get("local-from")!!.text().toLong()
    fun localFrom() = disk.view(::localFrom)
    fun cursor(key: String) = disk.view { it.get("cursor/$key")?.text()?.toLong() }
    fun metadata(key: String) = disk.view { it.get("meta/$key")?.text() }
    fun saveMetadata(key: String, value: String) = disk.update { it.put("meta/$key", value.bytes()) }

    internal fun partition(key: CandleKey, time: Long): Long =
        if (key.interval.seconds >= Interval.DAY.seconds) Interval.WEEK.start(time) else Interval.DAY.start(time)

    private fun prefix(key: CandleKey, partition: Long): String {
        val table = if (key.interval.seconds >= Interval.DAY.seconds) "calendar" else "bars"
        return "$table/${key.currency}/${stamp(partition)}/${key.interval.code}/${key.symbol}/"
    }

    private fun step(key: CandleKey) = if (key.interval.seconds >= Interval.DAY.seconds) 7 * DAY_MILLIS else DAY_MILLIS

    internal fun put(view: DiskUpdate, key: CandleKey, row: DiskCandle) {
        val name = prefix(key, partition(key, row.bar.time)) + stamp(row.bar.time)
        view.put(name, mapper.writeValueAsBytes(row))
    }

    internal fun writeRaw(view: DiskUpdate, record: JournalRecord): Boolean {
        val bar = requireNotNull(record.bar)
        val key = CandleKey(record.symbol, QuoteCurrency.USDT, Interval.SECOND)
        val name = prefix(key, partition(key, bar.time)) + stamp(bar.time)
        val prior = view.get(name)?.let { mapper.readValue(it, DiskCandle::class.java) }
        if (prior != null && (prior.rank > record.source.rank ||
                prior.rank == record.source.rank && prior.revision >= record.revision)) return false
        put(view, key, DiskCandle(bar, record.source.rank, record.revision))
        return true
    }

    fun page(query: CandleQuery): List<Bar> = disk.view {
        page(it, query, historyCutoff(query.key.currency, clock.instant()))
    }

    internal fun page(view: DiskView, query: CandleQuery, cutoff: Long): List<Bar> {
        val before = minOf(query.before, clock.millis() + 1)
        if (before <= cutoff) return emptyList()
        var part = partition(query.key, before - 1)
        val first = partition(query.key, cutoff)
        val result = ArrayList<Bar>(query.limit)
        while (part >= first && result.size < query.limit) {
            val prefix = prefix(query.key, part)
            view.scan(prefix + stamp(cutoff), prefix + stamp(before), true) { rows ->
                rows.take(query.limit - result.size).forEach { result += bar(it) }
            }
            part -= step(query.key)
        }
        return result.asReversed()
    }

    fun between(key: CandleKey, start: Long, end: Long) = disk.view { between(it, key, start, end) }

    internal fun between(view: DiskView, key: CandleKey, start: Long, end: Long): List<Bar> {
        val bars = mutableListOf<Bar>()
        for (part in partition(key, start) until end step step(key)) {
            val prefix = prefix(key, part)
            view.scan(prefix + stamp(start), prefix + stamp(end)) { rows -> rows.forEach { bars += bar(it) } }
        }
        return bars
    }

    fun firstMissingSeconds(symbol: String, start: Long, end: Long): LongRange? {
        val key = CandleKey(symbol, QuoteCurrency.USDT, Interval.SECOND)
        var expected = start
        for (bar in between(key, start, end)) {
            if (bar.time > expected) return expected until bar.time
            expected = bar.time + 1000
        }
        return if (expected < end) expected until end else null
    }

    internal fun encode(key: CandleObjectKey): ByteArray = disk.view { view ->
        val prefix = prefix(CandleKey(key.symbol, QuoteCurrency.USDT, Interval.SECOND), key.day)
        view.scan(prefix, afterPrefix(prefix)) { rows -> DailyCandleCodec.encode(key.day, rows.map(::bar)) }
    }

    private fun bar(entry: DiskEntry) = mapper.readValue(entry.value, DiskCandle::class.java).bar

    internal fun pending(view: DiskView, day: Long): List<PendingObject> {
        val prefix = "object/${stamp(day)}/"
        return view.entries(prefix).mapNotNull {
            val symbol = it.key.removePrefix(prefix)
            val revision = it.value.text().toLong()
            if (view.get("pack-receipt/${stamp(day)}/$symbol")?.text()?.toLong() == revision) null
            else PendingObject(CandleObjectKey(symbol, day), revision)
        }
    }

    internal fun confirm(item: PendingObject, checksum: String) = disk.update { tx ->
        val suffix = "${stamp(item.key.day)}/${item.key.symbol}"
        if (tx.get("object/$suffix")?.text()?.toLong() == item.revision) {
            tx.put("pack-receipt/$suffix", item.revision.toString().bytes())
            tx.put("pack/${item.key.symbol}/${stamp(item.key.day)}", checksum.bytes())
        }
    }

    internal fun packs(view: DiskView, symbol: String, from: Long, before: Long): List<CandlePack> {
        val published = minOf(localFrom(view), before)
        if (published <= from) return emptyList()
        val prefix = "pack/$symbol/"
        return view.scan(prefix + stamp(from), prefix + stamp(published), reverse = true) { rows ->
            rows.map { CandlePack(CandleObjectKey(symbol, it.key.removePrefix(prefix).toLong()), it.value.text()) }
                .toList()
        }
    }

    internal fun publish(day: Long): Boolean = disk.update { tx ->
        if (localFrom(tx) != day) return@update true
        if (pending(tx, day).isNotEmpty()) return@update false
        tx.put("local-from", (day + DAY_MILLIS).toString().bytes())
        true
    }

    internal fun prunePublished(): Boolean {
        var day = disk.view { it.get("cleanup-from")!!.text().toLong() }
        val published = localFrom()
        while (day < published) {
            val end = day + DAY_MILLIS
            val weekClosed = Interval.WEEK.start(end) == end
            val from = if (weekClosed) Interval.WEEK.start(day) else day
            val busy = disk.view { view ->
                view.scan("work/${stamp(from)}", "work/${stamp(end)}") { rows ->
                    rows.any { weekClosed || !it.key.contains("/1W/") }
                }
            }
            if (busy) return false
            val ranges = listOf("object", "receipt", "pack-receipt", "members").map {
                "$it/${stamp(day)}" to "$it/${stamp(end)}"
            }.toMutableList()
            for (currency in QuoteCurrency.entries) {
                ranges += "bars/$currency/${stamp(day)}" to "bars/$currency/${stamp(end)}"
                if (weekClosed) ranges += "calendar/$currency/${stamp(from)}" to "calendar/$currency/${stamp(end)}"
            }
            disk.prune(ranges, "cleanup-from", end)
            for (currency in QuoteCurrency.entries) {
                disk.compact("bars/$currency/${stamp(day)}", "bars/$currency/${stamp(end)}")
            }
            day = end
        }
        return true
    }

    fun trimExpired() {
        val today = Interval.DAY.start(clock.millis())
        if (disk.view { it.get("last-retention")?.text()?.toLong() } == today) return
        val ranges = mutableListOf<Pair<String, String>>()
        for (currency in QuoteCurrency.entries) {
            val keep = Interval.DAY.start(historyCutoff(currency, clock.instant()))
            val end = if (properties.dailyArchive) minOf(keep, localFrom()) else keep
            ranges += "bars/$currency/" to "bars/$currency/${stamp(end)}"
            ranges += "calendar/$currency/" to "calendar/$currency/${stamp(Interval.WEEK.start(end))}"
            if (currency == QuoteCurrency.USDT) {
                for (table in listOf("members", "object", "receipt")) ranges += "$table/" to "$table/${stamp(end)}"
            }
        }
        val fxCutoff = historyCutoff(QuoteCurrency.KRW, clock.instant())
        // Keep the predecessor needed to convert the first retained second.
        for (prefix in listOf("rate/", "coverage/")) {
            val seed = disk.view { it.latest(prefix, prefix + stamp(fxCutoff)) }
            if (seed != null) ranges += prefix to seed.key
        }
        disk.prune(ranges, "last-retention", today)
    }

    @PreDestroy override fun close() = disk.close()
}
