package com.papertrading.market

import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

data class Level(val price: BigDecimal, val quantity: BigDecimal)
data class Book(val bids: List<Level>, val asks: List<Level>, val time: Long)
data class Trade(val id: String, val price: BigDecimal, val quantity: BigDecimal, val time: Long, val side: String)
data class Ticker(
    val symbol: String, val price: BigDecimal, val high: BigDecimal, val low: BigDecimal,
    val volume: BigDecimal, val change: BigDecimal, val time: Long,
)
data class Rate(val time: Long, val price: BigDecimal, val receivedAt: Long)

// A null symbol refreshes shared state such as exchange connectivity or the conversion rate.
data class MarketChange(val symbol: String? = null, val tickers: Set<String> = emptySet()) {
    fun includes(selection: String?): Boolean {
        if (tickers.isNotEmpty()) return selection == null || selection in tickers
        return symbol == null || symbol == selection
    }
}

data class CandleTicks(val seconds: List<Bar>, val trades: List<Trade>)

class SymbolState {
    private val bars = TreeMap<Long, Bar>()
    private val trades = TreeMap<Long, Trade>()
    private var forming: TradeCandle? = null
    private var book: Book? = null
    private var ticker: Ticker? = null

    @Synchronized fun put(bar: Bar) {
        if (forming?.time == bar.time) forming = null
        rememberBar(bar)
    }

    private fun rememberBar(bar: Bar) {
        bars[bar.time] = bar
        while (bars.size > 1800) bars.pollFirstEntry()
    }
    @Synchronized fun put(trade: Trade) {
        rememberTrade(trade)
        val time = Interval.SECOND.start(trade.time)
        if (time < (bars.lastEntry()?.key ?: 0L) || bars[time]?.complete == true) return
        val candle = forming?.takeIf { it.time == time } ?: TradeCandle(time).also { forming = it }
        candle.add(trade)?.let(::rememberBar)
    }

    @Synchronized fun seedTrade(trade: Trade, now: Long) {
        if (Interval.SECOND.start(trade.time) == Interval.SECOND.start(now)) put(trade)
        else rememberTrade(trade)
    }

    private fun rememberTrade(trade: Trade) {
        trades[trade.id.toLong()] = trade
        while (trades.size > 100) trades.pollFirstEntry()
    }
    @Synchronized fun put(value: Book) { book = value }
    @Synchronized fun put(value: Ticker) {
        if (value.time >= (ticker?.time ?: 0)) ticker = value
    }
    @Synchronized fun candleTicks() = CandleTicks(bars.values.toList(), trades.descendingMap().values.toList())
    @Synchronized fun book(): Book? = book
    @Synchronized fun ticker(): Ticker? = ticker
    @Synchronized fun clearDetail() {
        book = null
        trades.clear()
    }
}

@Component
class LiveMarket {
    private val symbols = ConcurrentHashMap<String, SymbolState>()
    private val rates = TreeMap<Long, Rate>()
    private val detailClients = ConcurrentHashMap<String, String>()
    @Volatile var binanceConnected = false
    @Volatile var upbitConnected = false
    @Volatile var fxConnectionStart = Long.MAX_VALUE

    fun symbol(symbol: String): SymbolState = symbols.computeIfAbsent(symbol) { SymbolState() }
    @Synchronized fun startFxStream(start: Long) {
        rates.clear()
        upbitConnected = false
        fxConnectionStart = start
    }
    @Synchronized fun put(rate: Rate) {
        rates[rate.time] = rate
        while (rates.size > 1800) rates.pollFirstEntry()
    }
    @Synchronized fun rate(): Rate? = if (upbitConnected) rates.lastEntry()?.value else null
    @Synchronized fun rateBefore(time: Long): BigDecimal? {
        if (!upbitConnected || time < fxConnectionStart) return null
        return rates.lowerEntry(time)?.value?.price
    }
    fun subscribeDetail(client: String, symbol: String?) {
        if (symbol == null) detailClients.remove(client) else detailClients[client] = symbol
    }

    fun detailSymbols(): List<String> = detailClients.values.toSortedSet().toList()
}
