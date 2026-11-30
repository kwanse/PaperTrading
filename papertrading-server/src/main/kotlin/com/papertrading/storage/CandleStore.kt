package com.papertrading.storage

import com.papertrading.MarketProperties
import com.papertrading.market.*
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Connection
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

@Repository
@DependsOnDatabaseInitialization
class CandleStore(
    val jdbc: JdbcTemplate,
    val transactions: TransactionTemplate,
    private val properties: MarketProperties,
    private val clock: Clock,
) {
    private val partitions = CandlePartitions(jdbc, transactions)
    private lateinit var ownership: Connection

    @PostConstruct fun initialize() {
        ownership = jdbc.dataSource!!.connection
        val owned = ownership.createStatement().use { statement ->
            statement.executeQuery("SELECT pg_try_advisory_lock(729401152)").use { result ->
                result.next()
                result.getBoolean(1)
            }
        }
        check(owned) { "시장 데이터 서버는 DB당 하나만 실행할 수 있습니다" }
        if (properties.dailyArchive) initializeArchive()
        ensurePartitions()
    }

    private fun initializeArchive() = transactions.executeWithoutResult {
        val today = Interval.DAY.start(clock.millis())
        val yesterday = today - DAY_MILLIS
        val created = jdbc.update(
            """INSERT INTO candle_archive_state (first_day, local_from, cleanup_from)
                SELECT first_day, first_day, first_day FROM (
                    SELECT CASE WHEN EXISTS (
                        SELECT 1 FROM candle WHERE interval='1s' AND currency='USDT'
                        AND open_time>=? AND open_time<?
                    ) THEN ?::bigint ELSE ?::bigint END AS first_day
                ) initial WHERE NOT EXISTS (SELECT 1 FROM candle_archive_state)
                ON CONFLICT DO NOTHING""", yesterday, today, yesterday, today,
        )
        if (created == 1) {
            jdbc.update(
                """INSERT INTO candle_archive_object (day_start,symbol)
                    SELECT DISTINCT open_time / 86400000 * 86400000,symbol FROM candle
                    WHERE open_time>=(SELECT first_day FROM candle_archive_state)
                    AND currency='USDT' AND interval='1s' ON CONFLICT DO NOTHING""",
            )
        }
    }

    fun archiveBoundary(lock: Boolean = false): ArchiveBoundary {
        val suffix = if (lock) " FOR SHARE" else ""
        return jdbc.queryForObject("SELECT first_day,local_from FROM candle_archive_state" + suffix,
            { row, _ -> ArchiveBoundary(row.getLong(1), row.getLong(2)) })!!
    }

    fun ensurePartitions() {
        if (properties.dailyArchive) {
            partitions.ensureLocal(Interval.DAY.start(clock.millis()), archiveBoundary().localFrom)
        } else {
            partitions.ensureHistorical(YearMonth.now(clock))
        }
    }

    fun pruneArchivedCandles(boundary: ArchiveBoundary) = partitions.pruneArchivedCandles(boundary)

    fun assertOwnership() {
        check(!ownership.isClosed && ownership.isValid(2)) { "시장 데이터 쓰기 소유권 연결이 끊겼습니다" }
    }

    fun page(
        query: CandleQuery,
        cutoff: Long = historyCutoff(query.key.currency, clock.instant()),
    ): List<Bar> {
        return jdbc.query(
            """SELECT * FROM candle WHERE symbol=? AND currency=? AND interval=?
                AND open_time>=? AND open_time<? ORDER BY open_time DESC LIMIT ?""",
            { row, _ -> readBar(row) }, query.key.symbol, query.key.currency.name,
            query.key.interval.code, cutoff, query.before, query.limit,
        ).reversed()
    }

    fun between(key: CandleKey, start: Long, end: Long): List<Bar> = jdbc.query(
        """SELECT * FROM candle WHERE symbol=? AND currency=? AND interval=?
            AND open_time>=? AND open_time<? ORDER BY open_time""",
        { row, _ -> readBar(row) }, key.symbol, key.currency.name, key.interval.code, start, end,
    )

    fun cursor(key: String): Long? = jdbc.query(
        "SELECT position FROM recovery_cursor WHERE key=?", { row, _ -> row.getLong(1) }, key,
    ).firstOrNull()

    fun enqueue(bucket: DirtyBucket) {
        jdbc.update(
            "INSERT INTO dirty_bucket VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
            bucket.key.symbol, bucket.key.currency.name, bucket.key.interval.code, bucket.start,
        )
    }

    fun writeBar(key: CandleKey, bar: Bar) {
        jdbc.update(
            """INSERT INTO candle
                (symbol,currency,interval,open_time,open,high,low,close,volume,quote_volume,samples,complete)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (symbol,currency,interval,open_time)
                DO UPDATE SET open=EXCLUDED.open,high=EXCLUDED.high,low=EXCLUDED.low,close=EXCLUDED.close,
                volume=EXCLUDED.volume,quote_volume=EXCLUDED.quote_volume,
                samples=EXCLUDED.samples,complete=EXCLUDED.complete""",
            key.symbol, key.currency.name, key.interval.code, bar.time, bar.open, bar.high,
            bar.low, bar.close, bar.volume, bar.quoteVolume, bar.samples, bar.complete,
        )
    }

    fun enqueueConversion(start: Long, end: Long) {
        val retention = historyCutoff(QuoteCurrency.KRW, clock.instant())
        val cutoff = if (properties.dailyArchive) maxOf(retention, archiveBoundary(lock = true).localFrom) else retention
        properties.symbols.forEach { symbol ->
            jdbc.update(
                """INSERT INTO dirty_bucket
                    SELECT DISTINCT symbol,'KRW','1s',open_time/900000*900000 FROM candle
                    WHERE symbol=? AND currency='USDT' AND interval='1s' AND open_time>=? AND open_time<?
                    ON CONFLICT DO NOTHING""", symbol, maxOf(start, cutoff), end,
            )
        }
    }

    fun trimExpired() {
        val oldestLocal = if (properties.dailyArchive) archiveBoundary().localFrom else Long.MAX_VALUE
        val cutoff = minOf(historyCutoff(QuoteCurrency.KRW, clock.instant()), oldestLocal)
        jdbc.update(
            """DELETE FROM candle WHERE (symbol,currency,interval,open_time) IN
                (SELECT symbol,currency,interval,open_time FROM candle
                WHERE currency='KRW' AND open_time<? LIMIT 10000)""", cutoff,
        )
        jdbc.update("DELETE FROM fx_rate WHERE open_time < (SELECT max(open_time) FROM fx_rate WHERE open_time<?)",
            cutoff - 1000)
        jdbc.update("DELETE FROM fx_coverage WHERE end_time<?", cutoff - 1000)
        val expiredBefore = minOf(historyCutoff(QuoteCurrency.USDT, clock.instant()), oldestLocal)
        val oldest = YearMonth.from(Instant.ofEpochMilli(expiredBefore).atZone(ZoneOffset.UTC))
        val partitions = jdbc.queryForList(
            "SELECT tablename FROM pg_tables WHERE schemaname='public' AND tablename LIKE 'candle_%'", String::class.java,
        )
        partitions.filter { it.matches(Regex("candle_[0-9]{4}_[0-9]{1,2}")) }.forEach { name ->
            val parts = name.split('_')
            if (YearMonth.of(parts[1].toInt(), parts[2].toInt()) < oldest) jdbc.execute("DROP TABLE $name")
        }
    }

    @PreDestroy fun close() { if (::ownership.isInitialized) ownership.close() }

    companion object {
        fun readBar(row: ResultSet) = Bar(
            row.getLong("open_time"), row.getBigDecimal("open"), row.getBigDecimal("high"),
            row.getBigDecimal("low"), row.getBigDecimal("close"), row.getBigDecimal("volume"),
            row.getBigDecimal("quote_volume"), row.getLong("samples"), row.getBoolean("complete"),
        )
    }
}
