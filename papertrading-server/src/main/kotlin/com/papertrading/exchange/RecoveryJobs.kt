package com.papertrading.exchange

import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.CandleStore
import com.papertrading.storage.Journals
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@Component
class RecoveryJobs(
    private val properties: MarketProperties,
    private val catalog: MarketCatalog,
    private val rest: ExchangeRest,
    private val store: CandleStore,
    private val journals: Journals,
    private val clock: Clock,
) {
    private companion object {
        const val PAGE_MILLIS = 1000L * 1000
        const val RECENT_WINDOW = 300_000L
    }

    private val logger = LoggerFactory.getLogger(javaClass)
    @Volatile final var error: String? = null
        private set

    @Scheduled(fixedDelay = 100, initialDelay = 2000) fun recentCandles() = guarded {
        val symbol = catalog.nextSymbol("recent") ?: return@guarded
        val end = closedBefore()
        val key = "recent:$symbol"
        val start = maxOf(store.cursor(key) ?: (end - RECENT_WINDOW),
            if (properties.dailyArchive) Interval.DAY.start(clock.millis())
            else historyCutoff(QuoteCurrency.USDT, clock.instant()) / 1000 * 1000)
        if (start >= end) return@guarded
        val pageEnd = minOf(end, start + PAGE_MILLIS)
        recoverPage(symbol, key, start, pageEnd)
    }

    @Scheduled(fixedDelay = 150, initialDelay = 4000) fun historicalCandles() = guarded {
        val symbol = catalog.nextSymbol("day") ?: return@guarded
        val cursor = historyStart(symbol)
        val day = Interval.DAY.start(cursor)
        // Reuse the verified part of this UTC day when upgrading an existing installation.
        val date = Instant.ofEpochMilli(day).atZone(ZoneOffset.UTC).toLocalDate()
        val dayKey = "day:$symbol:$date"
        val start = maxOf(cursor, store.cursor(dayKey) ?: day)
        val end = minOf(start + PAGE_MILLIS, day + Interval.DAY.seconds * 1000, closedBefore())
        if (start >= end) return@guarded
        val key = if (properties.dailyArchive) historyKey(symbol) else dayKey
        recoverPage(symbol, key, start, end)
    }

    fun archiveBefore(): Long {
        if (!properties.dailyArchive) return 0
        return catalog.symbols.minOfOrNull { store.cursor(historyKey(it)) ?: 0L } ?: 0L
    }

    private fun historyKey(symbol: String) = "history-through:$symbol"

    private fun historyStart(symbol: String): Long {
        if (!properties.dailyArchive) return Interval.DAY.start(clock.millis())
        val cutoff = historyCutoff(QuoteCurrency.USDT, clock.instant())
        return maxOf(store.localFrom(), store.cursor(historyKey(symbol)) ?: 0, Interval.DAY.start(cutoff))
    }

    private fun closedBefore() = Interval.SECOND.start(clock.millis()) - 2000

    private fun recoverPage(symbol: String, key: String, start: Long, end: Long) {
        val missing = store.firstMissingSeconds(symbol, start, end)
        if (missing == null) {
            append(emptyList(), Coverage(key, start, end, end))
            return
        }
        val bars = rest.candles(symbol, missing)
        val records = bars.map { JournalRecord(RecordKind.CANDLE, symbol, it, Source.REST, clock.millis()) }
        val cursor = bars.lastOrNull()?.time?.plus(1000) ?: (missing.last + 1)
        append(records, Coverage(key, start, cursor, cursor))
    }

    private fun append(records: List<JournalRecord>, coverage: Coverage) {
        journals.history.append(records + JournalRecord(RecordKind.COVERAGE, coverage = coverage))
    }

    private fun guarded(action: () -> Unit) {
        if (!properties.enabled || journals.history.pending() > properties.maxPendingRecords / 2) return
        try {
            action()
            error = null
        } catch (failure: Exception) {
            error = failure.message
            logger.warn("REST 데이터 복구 실패; 저장된 커서에서 재시도합니다", failure)
        }
    }
}
