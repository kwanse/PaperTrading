package com.papertrading.storage

import com.papertrading.market.Bar
import com.papertrading.market.Coverage
import com.papertrading.market.JournalRecord
import java.math.BigDecimal
import java.util.TreeMap

internal object LocalFxRates {
    fun put(tx: DiskUpdate, record: JournalRecord): Boolean {
        val price = requireNotNull(record.rate)
        require(price.signum() > 0) { "환율은 양수여야 합니다" }
        val key = "rate/${stamp(record.time)}"
        val old = tx.get(key)?.text()?.split('|')
        if (old != null && (old[0].toInt() > record.source.rank ||
                old[0].toInt() == record.source.rank && old[1].toLong() >= record.revision)) return false
        tx.put(key, "${record.source.rank}|${record.revision}|$price".bytes())
        return true
    }

    fun cover(tx: DiskUpdate, coverage: Coverage): LongRange? {
        val predecessor = tx.latest("coverage/", "coverage/${stamp(coverage.start + 1)}")
        val coveredThrough = predecessor?.value?.text()?.toLong() ?: -1
        if (coveredThrough >= coverage.end) return null
        var start = coverage.start
        var end = coverage.end
        if (predecessor != null && coveredThrough >= start) {
            start = predecessor.time()
        }
        val overlapping = tx.scan("coverage/${stamp(start)}", "coverage/${stamp(end + 1)}") { it.toList() }
        for (entry in overlapping) {
            end = maxOf(end, entry.value.text().toLong())
            tx.remove(entry.key)
        }
        tx.put("coverage/${stamp(start)}", end.toString().bytes())
        return maxOf(coverage.start, coveredThrough + 1)..end
    }

    fun nextRate(view: DiskView, time: Long): Long? =
        view.scan("rate/${stamp(time + 1)}", afterPrefix("rate/")) { it.firstOrNull()?.time() }

    fun convert(view: DiskView, bars: List<Bar>): List<Bar> {
        if (bars.isEmpty()) return emptyList()
        val start = bars.first().time
        val end = bars.last().time + 1
        val rates = TreeMap<Long, BigDecimal>()
        val ranges = TreeMap<Long, Long>()
        fun addRate(entry: DiskEntry) { rates[entry.time()] = entry.value.text().substringAfterLast('|').toBigDecimal() }
        fun addRange(entry: DiskEntry) { ranges[entry.time()] = entry.value.text().toLong() }
        view.latest("rate/", "rate/${stamp(start)}")?.let(::addRate)
        view.scan("rate/${stamp(start)}", "rate/${stamp(end)}") { it.forEach(::addRate) }
        val earliest = rates.firstEntry()?.key ?: return emptyList()
        view.latest("coverage/", "coverage/${stamp(earliest)}")?.let(::addRange)
        view.scan("coverage/${stamp(earliest)}", "coverage/${stamp(end)}") { it.forEach(::addRange) }
        return bars.mapNotNull { bar ->
            val rate = rates.lowerEntry(bar.time) ?: return@mapNotNull null
            val verifiedThrough = ranges.floorEntry(rate.key)?.value ?: return@mapNotNull null
            if (verifiedThrough >= bar.time) bar.convert(rate.value) else null
        }
    }

    private fun DiskEntry.time() = key.substringAfterLast('/').toLong()
}
