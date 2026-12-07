package com.papertrading.api

import com.papertrading.exchange.MarketCatalog
import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.CandleDayPublished
import com.papertrading.storage.CandleHistory
import com.papertrading.storage.Journals
import com.papertrading.storage.StorageJobs
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock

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
data class MarketsOverview(
    val symbols: List<String>, val tickers: List<Ticker>, val rate: Rate?, val status: MarketStatus,
)
data class CandlePage(val candles: List<Bar>, val before: Long?, val cutoff: Long)

@Service
class MarketQueries(
    private val properties: MarketProperties,
    private val catalog: MarketCatalog,
    private val history: CandleHistory,
    private val live: LiveMarket,
    private val journals: Journals,
    private val storage: StorageJobs,
    private val clock: Clock,
) {
    private val candles = LiveCandleSeries(history, live, clock)

    @EventListener(CandleDayPublished::class)
    fun invalidateRecentCandles() = candles.invalidate()

    fun symbols() = catalog.symbols

    fun validate(key: CandleKey) {
        val supported = if (key.symbol.startsWith("KRW-")) key.currency == QuoteCurrency.KRW && key.symbol in catalog.wonNames
            else catalog.contains(key.symbol)
        require(supported) { "수집하지 않는 종목입니다: ${key.symbol}" }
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
        return captureSnapshot(key).value
    }

    internal fun captureSnapshot(key: CandleKey, rate: Rate? = live.rate()): Lazy<MarketSnapshot> {
        val state = live.symbol(key.symbol)
        if (key.symbol.startsWith("KRW-")) {
            val snapshot = MarketSnapshot(key.symbol, key.currency, key.interval.code, emptyList(), state.ticker(),
                state.book(), state.candleTicks().trades, rate, status(), 0)
            return lazyOf(snapshot)
        }
        val factor = if (key.currency == QuoteCurrency.USDT) BigDecimal.ONE else rate?.price
        val ticks = state.candleTicks()
        val ticker = state.ticker()
        val book = state.book()
        val now = clock.instant()
        return lazy {
            val bars = candles.recent(key, ticks.seconds, rate, now)
            MarketSnapshot(key.symbol, key.currency, key.interval.code, bars,
                ticker?.let { if (factor != null) convert(it, factor) else null },
                book?.let { if (factor != null) convert(it, factor) else null },
                if (factor == null) emptyList() else ticks.trades.map { it.copy(price = it.price * factor) },
                rate, status(), historyCutoff(key.currency, now))
        }
    }

    fun overview(currency: QuoteCurrency): MarketsOverview {
        val symbols = catalog.symbols
        val rate = live.rate()
        val factor = if (currency == QuoteCurrency.USDT) BigDecimal.ONE else rate?.price
        val tickers = if (factor == null) emptyList() else symbols.mapNotNull {
            val ticker = live.symbol(it).ticker() ?: return@mapNotNull null
            if (currency == QuoteCurrency.USDT) ticker else convert(ticker, factor)
        }
        return MarketsOverview(symbols, tickers, rate, status())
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
