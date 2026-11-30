package com.papertrading.exchange

import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.CandleStore
import com.papertrading.storage.Journals
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

@Component
class RecoveryJobs(
    private val properties: MarketProperties,
    private val rest: ExchangeRest,
    private val store: CandleStore,
    private val journals: Journals,
    private val clock: Clock,
) {
    private var symbolIndex = 0
    private var daySymbolIndex = 0
    private val logger = LoggerFactory.getLogger(javaClass)
    @Volatile final var error: String? = null
        private set

    @Scheduled(fixedDelay = 1000, initialDelay = 2000) fun recentCandles() = guarded {
        val symbol = properties.symbols[Math.floorMod(symbolIndex++, properties.symbols.size)]
        val end = clock.millis() / 1000 * 1000 - 2000
        val key = "recent:$symbol"
        val start = maxOf(store.cursor(key) ?: (end - 300_000),
            if (properties.dailyArchive) Interval.DAY.start(clock.millis())
            else historyCutoff(QuoteCurrency.USDT, clock.instant()) / 1000 * 1000)
        if (start >= end) return@guarded
        val pageEnd = minOf(end, start + 1_000_000)
        val bars = rest.candles(symbol, start until pageEnd)
        val records = bars.map { JournalRecord(RecordKind.CANDLE, symbol, it, Source.REST, clock.millis()) }
        val cursor = bars.lastOrNull()?.time?.plus(1000) ?: pageEnd
        append(records, Coverage(key, start, cursor, cursor))
    }

    @Scheduled(fixedDelay = 1500, initialDelay = 1000) fun recentRates() = guarded {
        val end = clock.millis() / 1000 * 1000 - 3000
        val key = "fx:recent"
        val start = maxOf(store.cursor(key) ?: (end - 180_000),
            if (properties.dailyArchive) Interval.DAY.start(clock.millis()) - 1000
            else historyCutoff(QuoteCurrency.KRW, clock.instant()) / 1000 * 1000 - 1000)
        if (start >= end) return@guarded
        val pageEnd = minOf(end, start + 180_000)
        val rows = rest.rates(pageEnd)
        if (rows.isEmpty()) return@guarded
        val seed = rows.lastOrNull { it.time < start }
        val selected = rows.filter { it.time >= start } + listOfNotNull(seed)
        val coverageStart = seed?.time ?: rows.first().time
        append(selected, Coverage(key, coverageStart, pageEnd, pageEnd))
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 4000) fun todayCandles() = guarded {
        val symbol = properties.symbols[Math.floorMod(daySymbolIndex++, properties.symbols.size)]
        val today = LocalDate.now(clock)
        val key = "day:$symbol:$today"
        val start = store.cursor(key) ?: today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val end = minOf(start + 1_000_000, clock.millis() / 1000 * 1000 - 300_000)
        if (start >= end) return@guarded
        val bars = rest.candles(symbol, start until end)
        val cursor = bars.lastOrNull()?.time?.plus(1000) ?: end
        append(bars.map { JournalRecord(RecordKind.CANDLE, symbol, it, Source.REST, clock.millis()) },
            Coverage(key, start, cursor, cursor))
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 5000) fun historicalRates() = guarded {
        val today = Interval.DAY.start(clock.millis())
        val key = if (properties.dailyArchive) "fx:day:$today" else "fx:history"
        val before = store.cursor(key) ?: (clock.millis() / 1000 * 1000 - 3000)
        val cutoff = if (properties.dailyArchive) today - 1000
            else historyCutoff(QuoteCurrency.KRW, clock.instant()) - 1000
        if (before < cutoff) return@guarded
        val rows = rest.rates(before)
        check(rows.isNotEmpty()) { "업비트 과거 테더 가격을 아직 가져오지 못했습니다" }
        val first = rows.first().time
        check(first < before) { "업비트 복구 커서가 전진하지 않습니다" }
        append(rows, Coverage(key, first, before, first))
    }

    private fun append(records: List<JournalRecord>, coverage: Coverage) {
        journals.history.append(records + JournalRecord(RecordKind.COVERAGE, coverage = coverage))
    }

    private fun guarded(action: () -> Unit) {
        if (!properties.enabled || journals.history.pending() > properties.maxPendingRecords / 2) return
        try {
            store.assertOwnership()
            action()
            error = null
        } catch (failure: Exception) {
            error = failure.message
            logger.warn("REST 데이터 복구 실패; 저장된 커서에서 재시도합니다", failure)
        }
    }
}
