package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.*
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.time.Clock

/** Explicit, read-only cutover from the previous PostgreSQL candle volume. */
internal class PreviousCandleImport(
    private val store: CandleStore,
    private val properties: MarketProperties,
    private val clock: Clock,
) {
    fun run() {
        if (store.metadata("postgres-import-complete") != null) return
        val url = properties.previousCandleUrl
        if (url.isBlank()) {
            check(store.metadata("postgres-import-started") == null) { "중단된 이전 캔들 가져오기 연결이 필요합니다" }
            return
        }
        DriverManager.getConnection(url, properties.previousCandleUser, properties.previousCandlePassword).use { db ->
            db.isReadOnly = true
            db.transactionIsolation = Connection.TRANSACTION_REPEATABLE_READ
            db.autoCommit = false
            val today = Interval.DAY.start(clock.millis())
            val from = previousBoundary(db, today)
            check(from <= today) { "이전 저장소의 이관 날짜가 현재 시각보다 늦습니다" }
            check(store.metadata("disk-in-use") == null) { "이전 캔들 가져오기는 새 인스턴스 저장 경로에서 실행하세요" }
            val start = minOf(store.localFrom(), from)
            store.disk.update { tx ->
                tx.put("meta/postgres-import-started", "1".bytes())
                tx.put("local-from", start.toString().bytes())
                tx.put("cleanup-from", start.toString().bytes())
            }
            copyBars(db, start)
            copyFx(db, start)
            copyProgress(db, start)
            db.commit()
            store.saveMetadata("postgres-import-complete", "1")
        }
    }

    private fun previousBoundary(db: Connection, today: Long): Long = db.createStatement().use { stmt ->
        val hasArchive = stmt.executeQuery("SELECT to_regclass('candle_archive_state') IS NOT NULL").use {
            it.next()
            it.getBoolean(1)
        }
        if (!hasArchive) return today - DAY_MILLIS
        stmt.executeQuery("SELECT local_from FROM candle_archive_state").use {
            if (it.next()) it.getLong(1) else today - DAY_MILLIS
        }
    }

    private fun copyBars(db: Connection, start: Long) {
        val week = Interval.WEEK.start(start)
        copy(db, """SELECT * FROM candle WHERE open_time>=$start OR
            (interval IN ('1D','1W') AND open_time>=$week)""") { tx, row ->
            val key = CandleKey(row.getString("symbol"), QuoteCurrency.valueOf(row.getString("currency")),
                Interval.parse(row.getString("interval")))
            val bar = Bar(row.getLong("open_time"), row.getBigDecimal("open"), row.getBigDecimal("high"),
                row.getBigDecimal("low"), row.getBigDecimal("close"), row.getBigDecimal("volume"),
                row.getBigDecimal("quote_volume"), row.getLong("samples"), row.getBoolean("complete"))
            store.put(tx, key, DiskCandle(bar, row.getInt("source_rank"), row.getLong("revision")))
            if (key.currency == QuoteCurrency.USDT && key.interval == Interval.SECOND) {
                tx.put("members/${stamp(Interval.FIFTEEN_MINUTES.start(bar.time))}/${key.symbol}", byteArrayOf())
                tx.put("object/${stamp(Interval.DAY.start(bar.time))}/${key.symbol}", "1".bytes())
            }
        }
    }

    private fun copyFx(db: Connection, start: Long) {
        copy(db, """SELECT * FROM fx_rate WHERE open_time>=$start
            OR open_time=(SELECT max(open_time) FROM fx_rate WHERE open_time<$start)""") { tx, row ->
            val value = "${row.getInt("source_rank")}|${row.getLong("revision")}|${row.getBigDecimal("close")}"
            tx.put("rate/${stamp(row.getLong("open_time"))}", value.bytes())
        }
        copy(db, "SELECT * FROM fx_coverage WHERE end_time>=$start") { tx, row ->
            tx.put("coverage/${stamp(row.getLong("start_time"))}", row.getLong("end_time").toString().bytes())
        }
    }

    private fun copyProgress(db: Connection, start: Long) {
        copy(db, "SELECT * FROM market_metadata") { tx, row ->
            tx.put("meta/${row.getString("key")}", row.getString("value").bytes())
        }
        copy(db, "SELECT * FROM recovery_cursor") { tx, row ->
            tx.put("cursor/${row.getString("key")}", row.getLong("position").toString().bytes())
        }
        copy(db, "SELECT * FROM ingest_checkpoint") { tx, row ->
            tx.put("checkpoint/${row.getString("producer")}", row.getLong("sequence").toString().bytes())
        }
        copy(db, "SELECT * FROM dirty_bucket WHERE open_time>=${Interval.WEEK.start(start)}") { tx, row ->
            val key = CandleKey(row.getString("symbol"), QuoteCurrency.valueOf(row.getString("currency")),
                Interval.parse(row.getString("interval")))
            val time = row.getLong("open_time")
            if (time >= start || key.interval == Interval.WEEK) enqueue(tx, DirtyBucket(key, time))
        }
    }

    private fun copy(db: Connection, sql: String, apply: (DiskUpdate, ResultSet) -> Unit) {
        db.prepareStatement(sql).use { statement ->
            statement.fetchSize = 1000
            statement.executeQuery().use { rows ->
                var ready = rows.next()
                while (ready) store.disk.update { tx ->
                    var count = 0
                    while (ready && count++ < 1000) {
                        apply(tx, rows)
                        ready = rows.next()
                    }
                }
            }
        }
    }
}
