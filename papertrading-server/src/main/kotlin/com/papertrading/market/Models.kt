package com.papertrading.market

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

enum class QuoteCurrency { USDT, KRW }

enum class Interval(val code: String, val seconds: Long) {
    SECOND("1s", 1), FIFTEEN_MINUTES("15m", 900), HOUR("1H", 3600),
    FOUR_HOURS("4H", 14400), DAY("1D", 86400), WEEK("1W", 604800);

    fun start(time: Long): Long {
        if (this != WEEK) return Math.floorDiv(time, seconds * 1000) * seconds * 1000
        return Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC)
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }

    fun child(): Interval = entries[ordinal - 1]
    fun parent(): Interval? = entries.getOrNull(ordinal + 1)

    companion object {
        fun parse(code: String): Interval = entries.firstOrNull { it.code == code }
            ?: throw IllegalArgumentException("지원하지 않는 캔들 간격입니다: $code")
    }
}

data class Bar(
    val time: Long,
    val open: BigDecimal,
    val high: BigDecimal,
    val low: BigDecimal,
    val close: BigDecimal,
    val volume: BigDecimal,
    val quoteVolume: BigDecimal,
    val samples: Long = 1,
    val complete: Boolean = true,
) {
    init {
        require(time >= 0 && time % 1000 == 0L)
        require(low.signum() > 0 && high >= low)
        require(open in low..high && close in low..high)
        require(volume.signum() >= 0 && quoteVolume.signum() >= 0)
        require(samples > 0)
    }

    fun convert(rate: BigDecimal): Bar {
        require(rate.signum() > 0)
        return copy(
            open = open * rate, high = high * rate, low = low * rate,
            close = close * rate, quoteVolume = quoteVolume * rate,
        )
    }
}

fun aggregate(bars: List<Bar>, interval: Interval): Bar? {
    if (bars.isEmpty()) return null
    val sorted = bars.sortedBy { it.time }
    val start = interval.start(sorted.first().time)
    require(sorted.all { interval.start(it.time) == start })
    require(sorted.map { it.time }.distinct().size == sorted.size)
    val samples = sorted.sumOf { it.samples }
    return Bar(
        start, sorted.first().open, sorted.maxOf { it.high }, sorted.minOf { it.low },
        sorted.last().close, sorted.sumOf { it.volume }, sorted.sumOf { it.quoteVolume },
        samples, samples == interval.seconds && sorted.all { it.complete },
    )
}

fun historyCutoff(currency: QuoteCurrency, now: Instant): Long = when (currency) {
    QuoteCurrency.USDT -> now.atZone(ZoneOffset.UTC).minusYears(5).toInstant().toEpochMilli()
    QuoteCurrency.KRW -> now.minusSeconds(30L * 86400).toEpochMilli()
}

enum class Source(val rank: Int) { ARCHIVE(1), WEBSOCKET(2), REST(3) }
enum class RecordKind { CANDLE, FX, COVERAGE }

data class JournalRecord(
    val kind: RecordKind,
    val symbol: String = "KRW-USDT",
    val bar: Bar? = null,
    val source: Source = Source.REST,
    val revision: Long = 0,
    val time: Long = 0,
    val rate: BigDecimal? = null,
    val coverage: Coverage? = null,
)

data class Coverage(val key: String, val start: Long, val end: Long, val cursor: Long) {
    init { require(start <= end) }
}

data class JournalEntry(val sequence: Long, val record: JournalRecord)
data class CandleKey(val symbol: String, val currency: QuoteCurrency, val interval: Interval)
data class CandleQuery(val key: CandleKey, val before: Long, val limit: Int = 300)
data class DirtyBucket(val key: CandleKey, val start: Long)
