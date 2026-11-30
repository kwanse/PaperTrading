package com.papertrading.storage

import com.papertrading.market.*
import com.papertrading.MarketProperties
import org.postgresql.PGConnection
import org.springframework.jdbc.datasource.DataSourceUtils
import org.springframework.stereotype.Component
import java.io.StringReader
import java.time.Clock
import java.util.UUID

@Component
class BatchWriter(
    private val store: CandleStore,
    private val clock: Clock,
    private val properties: MarketProperties = MarketProperties(),
) {
    fun flush(journal: DurableJournal): Int {
        val entries = journal.read(5000)
        if (entries.isEmpty()) return 0
        commit(journal.producer, entries)
        journal.acknowledge(entries.last().sequence)
        return entries.size
    }

    fun commit(producer: UUID, entries: List<JournalEntry>) {
        store.assertOwnership()
        store.transactions.executeWithoutResult {
            store.jdbc.update("INSERT INTO ingest_checkpoint VALUES (?,0) ON CONFLICT DO NOTHING", producer)
            val checkpoint = store.jdbc.queryForObject(
                "SELECT sequence FROM ingest_checkpoint WHERE producer=? FOR UPDATE", Long::class.java, producer,
            )!!
            val pending = entries.filter { it.sequence > checkpoint }
            if (pending.isEmpty()) return@executeWithoutResult
            require(pending.first().sequence == checkpoint + 1) { "수집 큐 시퀀스에 누락이 있습니다" }
            require(pending.zipWithNext().all { (a, b) -> b.sequence == a.sequence + 1 })
            val records = pending.map { it.record }
            writeCandles(records.filter { it.kind == RecordKind.CANDLE })
            writeRates(records.filter { it.kind == RecordKind.FX })
            records.filter { it.kind == RecordKind.COVERAGE }.forEach { writeCoverage(it.coverage!!) }
            store.jdbc.update(
                "UPDATE ingest_checkpoint SET sequence=? WHERE producer=?", pending.last().sequence, producer,
            )
        }
    }

    private fun writeCandles(records: List<JournalRecord>) {
        if (records.isEmpty()) return
        val cutoff = if (properties.dailyArchive) store.archiveBoundary(lock = true).localFrom
            else historyCutoff(QuoteCurrency.USDT, clock.instant())
        store.jdbc.execute(
            """CREATE TEMP TABLE candle_stage
                (symbol text,open_time bigint,open numeric,high numeric,low numeric,close numeric,
                volume numeric,quote_volume numeric,source_rank int,revision bigint) ON COMMIT DROP""",
        )
        val csv = records.joinToString("\n", postfix = "\n") { record ->
            val bar = record.bar!!
            require(record.symbol.matches(Regex("[A-Z0-9]+")))
            listOf(record.symbol, bar.time, bar.open, bar.high, bar.low, bar.close,
                bar.volume, bar.quoteVolume, record.source.rank, record.revision).joinToString(",")
        }
        val connection = DataSourceUtils.getConnection(store.jdbc.dataSource!!)
        connection.unwrap(PGConnection::class.java).copyAPI.copyIn(
            "COPY candle_stage FROM STDIN WITH (FORMAT csv)", StringReader(csv),
        )
        store.jdbc.update(
            """INSERT INTO candle
                (symbol,currency,interval,open_time,open,high,low,close,volume,quote_volume,source_rank,revision)
                SELECT DISTINCT ON (symbol,open_time) symbol,'USDT','1s',open_time,open,high,low,close,
                volume,quote_volume,source_rank,revision FROM candle_stage WHERE open_time>=?
                ORDER BY symbol,open_time,source_rank DESC,revision DESC
                ON CONFLICT (symbol,currency,interval,open_time) DO UPDATE SET
                open=EXCLUDED.open,high=EXCLUDED.high,low=EXCLUDED.low,close=EXCLUDED.close,
                volume=EXCLUDED.volume,quote_volume=EXCLUDED.quote_volume,
                source_rank=EXCLUDED.source_rank,revision=EXCLUDED.revision
                WHERE (EXCLUDED.source_rank,EXCLUDED.revision)>(candle.source_rank,candle.revision)""",
            cutoff,
        )
        store.jdbc.update(
            """INSERT INTO dirty_bucket SELECT DISTINCT symbol,'USDT','15m',open_time/900000*900000
                FROM candle_stage WHERE open_time>=? ON CONFLICT DO NOTHING""",
            cutoff,
        )
        store.jdbc.update(
            """INSERT INTO dirty_bucket SELECT DISTINCT symbol,'KRW','1s',open_time/900000*900000
                FROM candle_stage WHERE open_time>=? ON CONFLICT DO NOTHING""",
            maxOf(cutoff, historyCutoff(QuoteCurrency.KRW, clock.instant())),
        )
        if (properties.dailyArchive) registerObjects(cutoff)
    }

    private fun registerObjects(cutoff: Long) {
        store.jdbc.update(
            """INSERT INTO candle_archive_object (day_start,symbol)
                SELECT DISTINCT open_time / 86400000 * 86400000, symbol
                FROM candle_stage WHERE open_time>=?
                ORDER BY 1,2
                ON CONFLICT (day_start,symbol) DO UPDATE SET revision=candle_archive_object.revision+1
                WHERE EXCLUDED.day_start < ?""", cutoff, Interval.DAY.start(clock.millis()),
        )
    }

    private fun writeRates(records: List<JournalRecord>) {
        if (records.isEmpty()) return
        store.jdbc.batchUpdate(
            """INSERT INTO fx_rate VALUES (?,?,?,?) ON CONFLICT (open_time) DO UPDATE SET
                close=EXCLUDED.close,source_rank=EXCLUDED.source_rank,revision=EXCLUDED.revision
                WHERE (EXCLUDED.source_rank,EXCLUDED.revision)>(fx_rate.source_rank,fx_rate.revision)""",
            records.map { arrayOf<Any>(it.time, it.rate!!, it.source.rank, it.revision) },
        )
        val last = records.maxOf { it.time }
        val next = store.jdbc.query(
            "SELECT open_time FROM fx_rate WHERE open_time>? ORDER BY open_time LIMIT 1",
            { row, _ -> row.getLong(1) }, last,
        ).firstOrNull() ?: (clock.millis() / 1000 * 1000)
        store.enqueueConversion(records.minOf { it.time } + 1000, next + 1000)
    }

    private fun writeCoverage(coverage: Coverage) {
        store.jdbc.update(
            "INSERT INTO recovery_cursor VALUES (?,?) ON CONFLICT (key) DO UPDATE SET position=EXCLUDED.position",
            coverage.key, coverage.cursor,
        )
        if (!coverage.key.startsWith("fx:")) return
        // A single batch writer owns FX coverage. Merge touching ranges so a previous
        // close can only be carried through time that was verified with REST.
        val bounds = store.jdbc.queryForMap(
            """SELECT LEAST(?,COALESCE(min(start_time),?)) AS start,
                GREATEST(?,COALESCE(max(end_time),?)) AS finish FROM fx_coverage
                WHERE start_time<=? AND end_time>=?""",
            coverage.start, coverage.start, coverage.end, coverage.end, coverage.end, coverage.start,
        )
        val start = (bounds["start"] as Number).toLong()
        val end = (bounds["finish"] as Number).toLong()
        store.jdbc.update("DELETE FROM fx_coverage WHERE start_time<=? AND end_time>=?", end, start)
        store.jdbc.update("INSERT INTO fx_coverage VALUES (?,?)", start, end)
        store.enqueueConversion(coverage.start, coverage.end + 1000)
    }
}
