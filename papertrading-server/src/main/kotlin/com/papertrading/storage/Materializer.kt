package com.papertrading.storage

import com.papertrading.market.*
import org.springframework.stereotype.Component
import java.time.Clock

@Component
class Materializer(private val store: CandleStore, private val clock: Clock) {
    fun next(): Boolean = store.transactions.execute {
        val bucket = store.jdbc.query(
            """SELECT * FROM dirty_bucket ORDER BY open_time DESC,
                CASE interval WHEN '1s' THEN 0 WHEN '15m' THEN 1 WHEN '1H' THEN 2
                WHEN '4H' THEN 3 WHEN '1D' THEN 4 ELSE 5 END
                LIMIT 1 FOR UPDATE SKIP LOCKED""",
            { row, _ -> DirtyBucket(
                CandleKey(row.getString("symbol"), QuoteCurrency.valueOf(row.getString("currency")),
                    Interval.parse(row.getString("interval"))), row.getLong("open_time"),
            ) },
        ).firstOrNull() ?: return@execute false
        if (bucket.key.interval == Interval.SECOND) convertSeconds(bucket) else rebuild(bucket)
        store.jdbc.update(
            "DELETE FROM dirty_bucket WHERE symbol=? AND currency=? AND interval=? AND open_time=?",
            bucket.key.symbol, bucket.key.currency.name, bucket.key.interval.code, bucket.start,
        )
        true
    } ?: false

    private fun rebuild(bucket: DirtyBucket) {
        val key = bucket.key
        val bars = store.between(key.copy(interval = key.interval.child()),
            bucket.start, bucket.start + key.interval.seconds * 1000)
        val result = aggregate(bars, key.interval) ?: return
        store.writeBar(key, result)
        enqueueParent(bucket)
    }

    private fun convertSeconds(bucket: DirtyBucket) {
        val start = maxOf(bucket.start, historyCutoff(QuoteCurrency.KRW, clock.instant()))
        val end = bucket.start + Interval.FIFTEEN_MINUTES.seconds * 1000
        store.jdbc.update(
            """INSERT INTO candle
                (symbol,currency,interval,open_time,open,high,low,close,volume,quote_volume,samples,complete)
                SELECT b.symbol,'KRW','1s',b.open_time,b.open*r.close,b.high*r.close,b.low*r.close,
                b.close*r.close,b.volume,b.quote_volume*r.close,1,true FROM candle b
                JOIN LATERAL (SELECT * FROM fx_rate WHERE open_time<b.open_time
                    ORDER BY open_time DESC LIMIT 1) r ON true
                WHERE b.symbol=? AND b.currency='USDT' AND b.interval='1s'
                AND b.open_time>=? AND b.open_time<?
                AND EXISTS (SELECT 1 FROM fx_coverage c WHERE c.start_time<=r.open_time
                    AND c.end_time>=b.open_time)
                ON CONFLICT (symbol,currency,interval,open_time) DO UPDATE SET
                open=EXCLUDED.open,high=EXCLUDED.high,low=EXCLUDED.low,close=EXCLUDED.close,
                volume=EXCLUDED.volume,quote_volume=EXCLUDED.quote_volume""",
            bucket.key.symbol, start, end,
        )
        store.enqueue(DirtyBucket(bucket.key.copy(interval = Interval.FIFTEEN_MINUTES), bucket.start))
    }

    private fun enqueueParent(bucket: DirtyBucket) {
        val parent = bucket.key.interval.parent() ?: return
        store.enqueue(DirtyBucket(bucket.key.copy(interval = parent), parent.start(bucket.start)))
    }
}
