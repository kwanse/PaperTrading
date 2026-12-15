package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.Interval
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.time.Clock

data class CandleDayPublished(val day: Long)

@Component
class DailyCandleArchive(
    private val store: CandleStore,
    private val objects: CandleObjectStorage,
    private val properties: MarketProperties,
    private val clock: Clock,
    private val events: ApplicationEventPublisher,
) {
    @Synchronized fun run(recoveredBefore: Long, flushPending: () -> Unit): Boolean {
        if (!properties.dailyArchive) return true
        val today = Interval.DAY.start(clock.millis())
        val readyBefore = minOf(today, Interval.DAY.start(recoveredBefore))
        var day = store.localFrom()
        if (day < readyBefore) flushPending()
        while (day < readyBefore) {
            do {
                val pending = store.disk.view { store.pending(it, day) }
                for (item in pending) upload(item)
            } while (!store.publish(day))
            events.publishEvent(CandleDayPublished(day))
            day += DAY_MILLIS
        }
        val cleaned = store.prunePublished()
        return cleaned && day >= today
    }

    private fun upload(item: PendingObject) {
        val bytes = store.encode(item.key)
        val receipt = objects.put(item.key, bytes)
        check(receipt == sha256(bytes)) { "캔들 업로드 체크섬 불일치: ${item.key}" }
        store.confirm(item, receipt)
    }
}
