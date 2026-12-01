package com.papertrading.market

internal class TradeCandle(val time: Long) {
    // REST and the trade stream can overlap, including after the recent-trades list has rolled over.
    private val ids = HashSet<Long>()
    private var firstId = Long.MAX_VALUE
    private var lastId = Long.MIN_VALUE
    private var bar: Bar? = null

    fun add(trade: Trade): Bar? {
        val id = trade.id.toLong()
        if (!ids.add(id)) return null
        val price = trade.price
        val quantity = trade.quantity
        val value = price * quantity
        val previous = bar
        val next = previous?.copy(
            open = if (id < firstId) price else previous.open,
            high = maxOf(previous.high, price),
            low = minOf(previous.low, price),
            close = if (id > lastId) price else previous.close,
            volume = previous.volume + quantity,
            quoteVolume = previous.quoteVolume + value,
        ) ?: Bar(time, price, price, price, price, quantity, value, complete = false)
        firstId = minOf(firstId, id)
        lastId = maxOf(lastId, id)
        bar = next
        return next
    }
}
