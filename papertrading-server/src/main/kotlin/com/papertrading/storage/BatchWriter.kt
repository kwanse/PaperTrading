package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.*
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

@Component
class BatchWriter(
    private val store: CandleStore,
    private val clock: Clock,
    private val properties: MarketProperties = MarketProperties(),
) {
    fun flush(journal: DurableJournal): Int = synchronized(journal.producer) {
        val entries = journal.read(5000)
        if (entries.isEmpty()) return@synchronized 0
        commit(journal.producer, entries, journal.acknowledgedSequence())
        journal.acknowledge(entries.last().sequence)
        entries.size
    }

    fun commit(producer: UUID, entries: List<JournalEntry>, acknowledged: Long = 0) {
        store.disk.update { tx ->
            val key = "checkpoint/$producer"
            val checkpoint = tx.get(key)?.text()?.toLong() ?: acknowledged
            val pending = entries.dropWhile { it.sequence <= checkpoint }
            if (pending.isEmpty()) return@update
            require(pending.first().sequence == checkpoint + 1 &&
                pending.zipWithNext().all { (a, b) -> b.sequence == a.sequence + 1 }) { "수집 큐 시퀀스 누락" }
            val floor = if (properties.dailyArchive) store.localFrom(tx)
                else historyCutoff(QuoteCurrency.USDT, clock.instant())
            val changed = linkedSetOf<CandleObjectKey>()
            val records = pending.map { it.record }
            for (record in records.filter { it.kind == RecordKind.CANDLE }) {
                recordCandle(tx, record, floor)?.let(changed::add)
            }
            for (objectKey in changed) {
                val revision = "object/${stamp(objectKey.day)}/${objectKey.symbol}"
                val previous = tx.get(revision)?.text()?.toLong() ?: 0
                tx.put(revision, (previous + 1).toString().bytes())
            }
            updateFx(tx, records, maxOf(floor, historyCutoff(QuoteCurrency.KRW, clock.instant())))
            if (tx.get("meta/disk-in-use") == null) tx.put("meta/disk-in-use", "1".bytes())
            tx.put(key, pending.last().sequence.toString().bytes())
        }
    }

    private fun recordCandle(tx: DiskUpdate, record: JournalRecord, floor: Long): CandleObjectKey? {
        require(record.symbol.endsWith("USDT") && '/' !in record.symbol) { "잘못된 수집 종목" }
        val bar = requireNotNull(record.bar)
        if (bar.time < floor || !store.writeRaw(tx, record)) return null
        val start = Interval.FIFTEEN_MINUTES.start(bar.time)
        val key = CandleKey(record.symbol, QuoteCurrency.USDT, Interval.FIFTEEN_MINUTES)
        tx.put("members/${stamp(start)}/${key.symbol}", byteArrayOf())
        enqueue(tx, DirtyBucket(key, start))
        if (bar.time >= historyCutoff(QuoteCurrency.KRW, clock.instant())) {
            enqueue(tx, DirtyBucket(key.copy(currency = QuoteCurrency.KRW, interval = Interval.SECOND), start))
        }
        return CandleObjectKey(key.symbol, Interval.DAY.start(bar.time))
    }

    private fun updateFx(tx: DiskUpdate, records: List<JournalRecord>, floor: Long) {
        val changes = records.filter { it.kind == RecordKind.FX && LocalFxRates.put(tx, it) }
        if (changes.isNotEmpty()) {
            val last = changes.maxOf { it.time }
            val end = LocalFxRates.nextRate(tx, last) ?: clock.millis()
            enqueueFx(tx, maxOf(changes.minOf { it.time } + 1000, floor), end + 1)
        }
        for (record in records.filter { it.kind == RecordKind.COVERAGE }) {
            val coverage = requireNotNull(record.coverage)
            tx.put("cursor/${coverage.key}", coverage.cursor.toString().bytes())
            if (coverage.key.startsWith("fx:")) {
                LocalFxRates.cover(tx, coverage)?.let { changed ->
                    enqueueFx(tx, maxOf(changed.first, floor), changed.last + 1)
                }
            }
        }
    }

    private fun enqueueFx(tx: DiskUpdate, start: Long, end: Long) {
        if (start >= end) return
        val interval = Interval.FIFTEEN_MINUTES
        for (bucket in interval.start(start) until end step interval.seconds * 1000) {
            tx.put("work/${stamp(bucket)}/0/fx", byteArrayOf())
        }
    }
}

internal fun enqueue(tx: DiskUpdate, bucket: DirtyBucket) {
    tx.put(workKey(bucket.key, bucket.start), byteArrayOf())
}

internal fun workKey(key: CandleKey, start: Long): String =
    "work/${stamp(start)}/${key.interval.ordinal + 1}/${key.interval.code}/${key.currency}/${key.symbol}"
