package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.Interval
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.stereotype.Component
import java.time.Clock

data class CandleDayPublished(val day: Long)

private data class PendingObject(val key: CandleObjectKey, val revision: Long)

@Component
class DailyCandleArchive(
    private val store: CandleStore,
    private val objects: CandleObjectStorage,
    private val properties: MarketProperties,
    private val clock: Clock,
    private val events: ApplicationEventPublisher,
) {
    fun run(flushPending: () -> Unit): Boolean {
        if (!properties.dailyArchive) return true
        store.assertOwnership()
        val today = Interval.DAY.start(clock.millis())
        var day = store.archiveBoundary().localFrom
        if (day < today) flushPending()
        while (day < today) {
            uploadDay(day)
            events.publishEvent(CandleDayPublished(day))
            day += DAY_MILLIS
        }
        return store.pruneArchivedCandles(store.archiveBoundary())
    }

    private fun uploadDay(day: Long) {
        do {
            for (item in pending(day)) {
                val bytes = encode(item.key)
                val receipt = objects.put(item.key, bytes)
                check(receipt == sha256(bytes)) { "캔들 업로드 체크섬 불일치: ${item.key}" }
                store.jdbc.update(
                    """UPDATE candle_archive_object SET uploaded_revision=?
                        WHERE day_start=? AND symbol=? AND revision=?""",
                    item.revision, day, item.key.symbol, item.revision,
                )
            }
        } while (!publishIfComplete(day))
    }

    private fun pending(day: Long): List<PendingObject> = store.jdbc.query(
        """SELECT symbol,revision FROM candle_archive_object WHERE day_start=?
            AND uploaded_revision IS DISTINCT FROM revision ORDER BY symbol""",
        { row, _ -> PendingObject(CandleObjectKey(row.getString(1), day), row.getLong(2)) }, day,
    )

    private fun encode(key: CandleObjectKey): ByteArray = store.transactions.execute {
        store.jdbc.query({ connection ->
            connection.prepareStatement(
                """SELECT * FROM candle WHERE symbol=? AND currency='USDT' AND interval='1s'
                    AND open_time>=? AND open_time<? ORDER BY open_time""",
            ).apply {
                setString(1, key.symbol)
                setLong(2, key.day)
                setLong(3, key.day + DAY_MILLIS)
                fetchSize = 2048
            }
        }, ResultSetExtractor { rows ->
            DailyCandleCodec.encode(key.day, generateSequence { if (rows.next()) CandleStore.readBar(rows) else null })
        })
    }!!

    private fun publishIfComplete(day: Long): Boolean = store.transactions.execute {
        // BatchWriter holds a shared lock from staging through receipt invalidation.
        val start = store.jdbc.queryForObject(
            "SELECT local_from FROM candle_archive_state FOR UPDATE", Long::class.java,
        )
        if (start != day) return@execute true
        if (pending(day).isNotEmpty()) return@execute false
        store.jdbc.update("UPDATE candle_archive_state SET local_from=?", day + DAY_MILLIS)
        true
    }!!
}
