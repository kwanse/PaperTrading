package com.papertrading.trading

import com.papertrading.market.Book
import com.papertrading.market.Level
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal data class UsedDepth(val run: UUID, val generation: Long, val cursor: BigDecimal, val used: BigDecimal)
internal data class DepthLevel(val level: Level, val generation: Long, val supplied: BigDecimal) {
    fun cursor(previous: UsedDepth?): BigDecimal {
        val withdrawn = supplied - level.quantity
        if (previous == null) return withdrawn
        val consumed = when {
            previous.run != run -> minOf(level.quantity, previous.used)
            previous.generation == generation -> previous.cursor
            else -> ZERO
        }
        return maxOf(withdrawn, consumed)
    }

    fun consume(cursor: BigDecimal, quantity: BigDecimal): UsedDepth {
        val next = cursor + quantity
        return UsedDepth(run, generation, next, level.quantity - (supplied - next))
    }

    companion object { val run: UUID = UUID.randomUUID() }
}

// Exchange books are absolute snapshots. Only an increase at a price supplies additional liquidity.
internal class MatchingDepth {
    private var last: Book? = null
    private var bids = emptyMap<BigDecimal, DepthLevel>()
    private var asks = emptyMap<BigDecimal, DepthLevel>()

    @Synchronized fun snapshot(current: () -> Book?): DepthSnapshot? {
        val book = current() ?: return null
        if (last !== book) {
            bids = advance(bids, book.bids)
            asks = advance(asks, book.asks)
            last = book
        }
        return DepthSnapshot(book.time, bids, asks, book.receivedAt)
    }

    private fun advance(old: Map<BigDecimal, DepthLevel>, levels: List<Level>) =
        levels.filter { it.price.signum() > 0 && it.quantity.signum() > 0 }.associate { level ->
            val key = level.price.stripTrailingZeros()
            val previous = old[key]
            val depth = if (previous == null) DepthLevel(level, generations.incrementAndGet(), level.quantity)
                else DepthLevel(level, previous.generation,
                    previous.supplied + maxOf(ZERO, level.quantity - previous.level.quantity))
            key to depth
        }

    companion object { private val generations = AtomicLong() }
}

internal data class DepthSnapshot(
    val time: Long, val bids: Map<BigDecimal, DepthLevel>, val asks: Map<BigDecimal, DepthLevel>, val receivedAt: Long,
)
