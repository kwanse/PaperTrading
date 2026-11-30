package com.papertrading.api

import com.github.benmanes.caffeine.cache.Caffeine
import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.CandleDayPublished
import com.papertrading.storage.CandleHistory
import com.papertrading.storage.CandleStore
import com.papertrading.storage.Journals
import com.papertrading.storage.StorageJobs
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration

data class MarketStatus(
    val binance: Boolean,
    val upbit: Boolean,
    val enabled: Boolean,
    val storageHealthy: Boolean,
    val pendingLive: Long,
    val pendingHistory: Long,
)
data class MarketSnapshot(
    val symbol: String,
    val currency: QuoteCurrency,
    val interval: String,
    val candles: List<Bar>,
    val ticker: Ticker?,
    val book: Book?,
    val trades: List<Trade>,
    val rate: Rate?,
    val status: MarketStatus,
    val cutoff: Long,
)
data class MarketsOverview(val tickers: List<Ticker>, val rate: Rate?, val status: MarketStatus)
data class CandlePage(val candles: List<Bar>, val before: Long?, val cutoff: Long)

@Service
class MarketQueries(
    private val properties: MarketProperties,
    private val store: CandleStore,
    private val history: CandleHistory,
    private val live: LiveMarket,
    private val journals: Journals,
    private val storage: StorageJobs,
    private val clock: Clock,
) {
    private val recent = Caffeine.newBuilder().maximumSize(512)
        .expireAfterWrite(Duration.ofMillis(750)).build<CandleKey, List<Bar>>()

    @EventListener(CandleDayPublished::class)
    fun invalidateRecentCandles() = recent.invalidateAll()

    fun validate(key: CandleKey) {
        require(key.symbol in properties.symbols) { "수집하지 않는 종목입니다: ${key.symbol}" }
    }

    fun candles(query: CandleQuery): CandlePage {
        validate(query.key)
        require(query.limit in 1..300 && query.before > 0)
        val before = minOf(query.before, clock.millis() + 1)
        val bars = history.page(query.copy(before = before))
        val cutoff = historyCutoff(query.key.currency, clock.instant())
        val cursor = bars.firstOrNull()?.time?.takeIf { bars.size == query.limit && it > cutoff }
        return CandlePage(bars, cursor, cutoff)
    }

    fun snapshot(key: CandleKey): MarketSnapshot {
        validate(key)
        val state = live.symbol(key.symbol)
        val rate = live.rate()
        val factor = if (key.currency == QuoteCurrency.USDT) BigDecimal.ONE else rate?.price
        val bars = recent.get(key) { loadRecent(it) }!!
        return MarketSnapshot(key.symbol, key.currency, key.interval.code, bars,
            state.ticker()?.let { if (factor != null) convert(it, factor) else null },
            state.book()?.let { if (factor != null) convert(it, factor) else null },
            if (factor == null) emptyList() else state.trades().map { it.copy(price = it.price * factor) },
            rate, status(), historyCutoff(key.currency, clock.instant()))
    }

    fun overview(currency: QuoteCurrency): MarketsOverview {
        val rate = live.rate()
        val factor = if (currency == QuoteCurrency.USDT) BigDecimal.ONE else rate?.price
        val tickers = if (factor == null) emptyList() else properties.symbols.mapNotNull {
            live.symbol(it).ticker()?.let { ticker -> convert(ticker, factor) }
        }
        return MarketsOverview(tickers, rate, status())
    }

    private fun loadRecent(key: CandleKey): List<Bar> {
        val bars = history.page(CandleQuery(key, clock.millis() + 1)).associateBy { it.time }.toMutableMap()
        if (key.interval == Interval.SECOND) mergePending(key, bars)
        else current(key)?.let { bars[it.time] = it }
        val cutoff = historyCutoff(key.currency, clock.instant())
        return bars.values.filter { it.time >= cutoff }.sortedBy { it.time }.takeLast(300)
    }

    private fun current(key: CandleKey): Bar? {
        val start = key.interval.start(clock.millis())
        val end = start + key.interval.seconds * 1000
        val child = key.copy(interval = key.interval.child())
        val children = store.between(child, start, end).associateBy { it.time }.toMutableMap()
        if (child.interval == Interval.SECOND) mergePending(child, children)
        else current(child)?.let { children[it.time] = it }
        return aggregate(children.values.filter { it.time in start until end }, key.interval)
    }

    private fun mergePending(key: CandleKey, bars: MutableMap<Long, Bar>) {
        live.symbol(key.symbol).bars().forEach { bar ->
            val converted = if (key.currency == QuoteCurrency.USDT) bar
                else live.rateBefore(bar.time)?.let { bar.convert(it).copy(complete = false) }
            if (converted != null) bars.putIfAbsent(bar.time, converted)
        }
    }

    private fun convert(ticker: Ticker, factor: BigDecimal) = ticker.copy(
        price = ticker.price * factor, high = ticker.high * factor,
        low = ticker.low * factor, volume = ticker.volume * factor,
    )
    private fun convert(book: Book, factor: BigDecimal) = book.copy(
        bids = book.bids.map { it.copy(price = it.price * factor) },
        asks = book.asks.map { it.copy(price = it.price * factor) },
    )
    private fun status() = MarketStatus(live.binanceConnected, live.upbitConnected,
        properties.enabled, storage.error == null, journals.live.pending(), journals.history.pending())
}
