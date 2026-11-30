package com.papertrading.storage

import com.papertrading.market.Interval
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

internal class CandlePartitions(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
) {
    fun ensureLocal(today: Long, localFrom: Long) {
        val week = Interval.WEEK.start(today)
        for (day in week..(today + 2 * DAY_MILLIS) step DAY_MILLIS) {
            ensureDayPartition(day, day >= localFrom)
        }
    }

    fun ensureHistorical(current: YearMonth) {
        var month = current.minusMonths(60)
        while (month <= current.plusMonths(1)) {
            val name = "candle_${month.year}_${month.monthValue}"
            val start = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            val end = month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            if (hasDayPartitions(start, end)) {
                for (day in start until end step DAY_MILLIS) ensureDayPartition(day, true)
            } else {
                jdbc.execute("CREATE TABLE IF NOT EXISTS $name PARTITION OF candle FOR VALUES FROM ($start) TO ($end)")
            }
            month = month.plusMonths(1)
        }
    }

    private fun dayTable(day: Long) = "candle_day_${day / DAY_MILLIS}"

    private fun partitionExists(name: String) = jdbc.queryForObject(
        "SELECT to_regclass(?) IS NOT NULL", Boolean::class.java, name,
    ) == true

    private fun hasDayPartitions(start: Long, end: Long) = jdbc.queryForObject(
        """SELECT EXISTS (SELECT 1 FROM generate_series(?::bigint,?::bigint) AS d
            WHERE to_regclass('candle_day_' || d) IS NOT NULL)""",
        Boolean::class.java, start / DAY_MILLIS, end / DAY_MILLIS - 1,
    ) == true

    private fun ensureDayPartition(day: Long, intraday: Boolean) {
        val month = YearMonth.from(Instant.ofEpochMilli(day).atZone(ZoneOffset.UTC))
        if (partitionExists("candle_${month.year}_${month.monthValue}")) return
        val name = dayTable(day)
        transactions.executeWithoutResult {
            jdbc.execute("""CREATE TABLE IF NOT EXISTS $name PARTITION OF candle
                FOR VALUES FROM ($day) TO (${day + DAY_MILLIS}) PARTITION BY LIST (interval)""")
            jdbc.execute("""CREATE TABLE IF NOT EXISTS ${name}_calendar PARTITION OF $name
                FOR VALUES IN ('1D','1W')""")
            if (intraday) jdbc.execute("""CREATE TABLE IF NOT EXISTS ${name}_intraday PARTITION OF $name
                FOR VALUES IN ('1s','15m','1H','4H')""")
        }
    }

    fun pruneArchivedCandles(boundary: ArchiveBoundary): Boolean {
        var day = jdbc.queryForObject("SELECT cleanup_from FROM candle_archive_state", Long::class.java)!!
        while (day < boundary.localFrom) {
            val end = day + DAY_MILLIS
            val weekStart = Interval.WEEK.start(day)
            val weekClosed = Interval.WEEK.start(end) == end
            val pendingFrom = if (weekClosed) weekStart else day
            val pending = jdbc.queryForObject(
                """SELECT EXISTS (SELECT 1 FROM dirty_bucket WHERE open_time>=? AND open_time<?
                    AND (interval<>'1W' OR ?))""", Boolean::class.java, pendingFrom, end, weekClosed,
            )
            if (pending == true) return false
            transactions.executeWithoutResult {
                pruneDay(day, false)
                if (weekClosed) {
                    for (date in maxOf(weekStart, boundary.firstDay) until end step DAY_MILLIS) {
                        pruneDay(date, true)
                    }
                }
                jdbc.update("DELETE FROM candle_archive_object WHERE day_start=?", day)
            }
            // Release partition DDL locks before taking the row lock used by chart readers.
            jdbc.update("UPDATE candle_archive_state SET cleanup_from=? WHERE cleanup_from=?", end, day)
            day = end
        }
        return true
    }

    private fun pruneDay(day: Long, includeCalendar: Boolean) {
        val name = dayTable(day)
        if (partitionExists(name)) {
            val target = if (includeCalendar) name else "${name}_intraday"
            jdbc.execute("DROP TABLE IF EXISTS $target")
            return
        }
        // Existing installations can still have monthly leaf partitions.
        val intervals = if (includeCalendar) "" else "AND interval NOT IN ('1D','1W')"
        jdbc.update("DELETE FROM candle WHERE open_time>=? AND open_time<? $intervals", day, day + DAY_MILLIS)
    }
}
