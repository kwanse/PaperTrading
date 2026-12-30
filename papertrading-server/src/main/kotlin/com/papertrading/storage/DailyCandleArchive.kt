package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.Interval
import com.papertrading.market.QuoteCurrency
import com.papertrading.market.historyCutoff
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
    private val blocks = ArchiveBlocks(store)

    @Synchronized fun run(recoveredBefore: Long, flushPending: () -> Unit): Boolean {
        if (!properties.dailyArchive) return true
        val today = Interval.DAY.start(clock.millis())
        val cutoff = historyCutoff(QuoteCurrency.USDT, clock.instant())
        blocks.expireBefore(Interval.DAY.start(cutoff), objects)
        val readyBefore = minOf(today, Interval.DAY.start(recoveredBefore))
        var day = store.localFrom()
        if (day < readyBefore) flushPending()
        while (day < readyBefore) {
            do {
                val pending = store.disk.view { store.pending(it, day) }
                for (key in pending) upload(key)
            } while (!store.publish(day))
            events.publishEvent(CandleDayPublished(day))
            day += DAY_MILLIS
        }
        val cleaned = store.prunePublished()
        return cleaned && day >= today
    }

    private fun upload(key: CandleObjectKey) {
        val upload = blocks.prepare(key)
        val receipt = objects.put(upload.key, upload.bytes)
        check(receipt == sha256(upload.bytes)) { "캔들 업로드 체크섬 불일치: $key" }
        blocks.confirm(upload, receipt)
    }
}
