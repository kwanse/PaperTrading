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

class SymbolState {
    private val bars = TreeMap<Long, Bar>()
    private val trades = TreeMap<Long, Trade>()
    private var book: Book? = null
    private var ticker: Ticker? = null

    @Synchronized fun put(bar: Bar) {
        bars[bar.time] = bar
        while (bars.size > 1800) bars.pollFirstEntry()
    }
    @Synchronized fun put(trade: Trade) {
        trades[trade.id.toLong()] = trade
        while (trades.size > 100) trades.pollFirstEntry()
    }
    @Synchronized fun put(value: Book) { book = value }
    @Synchronized fun put(value: Ticker) { ticker = value }
    @Synchronized fun bars(): List<Bar> = bars.values.toList()
    @Synchronized fun trades(): List<Trade> = trades.descendingMap().values.toList()
    @Synchronized fun book(): Book? = book
    @Synchronized fun ticker(): Ticker? = ticker
    @Synchronized fun clearBook() { book = null }
}

@Component
class LiveMarket {
    private val symbols = ConcurrentHashMap<String, SymbolState>()
    private val rates = TreeMap<Long, Rate>()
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
    fun disconnected() {
        binanceConnected = false
        symbols.values.forEach { it.clearBook() }
    }
}
