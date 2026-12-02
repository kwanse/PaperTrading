package com.papertrading.storage

import com.papertrading.market.*
import org.springframework.stereotype.Component
import java.time.Clock

@Component
class Materializer(private val store: CandleStore, private val clock: Clock) {
    fun next(): Boolean = store.disk.update { tx ->
        val work = tx.scan("work/", afterPrefix("work/")) { it.firstOrNull() } ?: return@update false
        val parts = work.key.split('/')
        val start = parts[1].toLong()
        if (parts[3] == "fx") {
            tx.entries("members/${stamp(start)}/").forEach {
                val key = CandleKey(it.key.substringAfterLast('/'), QuoteCurrency.KRW, Interval.SECOND)
                enqueue(tx, DirtyBucket(key, start))
            }
        } else {
            val key = CandleKey(parts[5], QuoteCurrency.valueOf(parts[4]), Interval.parse(parts[3]))
            if (key.interval == Interval.SECOND) convertSeconds(tx, key, start) else rebuild(tx, key, start)
        }
        tx.remove(work.key)
        true
    }

    private fun convertSeconds(tx: DiskUpdate, key: CandleKey, start: Long) {
        val end = start + Interval.FIFTEEN_MINUTES.seconds * 1000
        val floor = maxOf(start, historyCutoff(QuoteCurrency.KRW, clock.instant()))
        if (floor >= end) return
        val seconds = store.between(tx, key.copy(currency = QuoteCurrency.USDT), floor, end)
        for (bar in LocalFxRates.convert(tx, seconds)) store.put(tx, key, DiskCandle(bar))
        enqueue(tx, DirtyBucket(key.copy(interval = Interval.FIFTEEN_MINUTES), start))
    }

    private fun rebuild(tx: DiskUpdate, key: CandleKey, start: Long) {
        val child = key.copy(interval = key.interval.child())
        val bars = store.between(tx, child, start, start + key.interval.seconds * 1000)
        val aggregate = aggregate(bars, key.interval) ?: return
        store.put(tx, key, DiskCandle(aggregate))
        val parent = key.interval.parent() ?: return
        enqueue(tx, DirtyBucket(key.copy(interval = parent), parent.start(start)))
    }
}
