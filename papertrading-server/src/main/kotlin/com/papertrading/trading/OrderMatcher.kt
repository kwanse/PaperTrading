package com.papertrading.trading

import com.papertrading.market.LiveMarket
import com.papertrading.market.OrderBookChanged
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import java.util.TreeSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private class PairOrders {
    private val buys = TreeSet(compareByDescending<QueuedOrder> { it.price }.thenBy { it.priority })
    private val sells = TreeSet(compareBy<QueuedOrder> { it.price }.thenBy { it.priority })
    private val orders = mutableMapOf<Pair<UUID, UUID>, QueuedOrder>()

    fun add(order: QueuedOrder) {
        orders[order.member to order.id] = order
        (if (order.side == Side.BUY) buys else sells).add(order)
    }

    fun remove(event: RemovedOrder) {
        val order = orders.remove(event.member to event.id) ?: return
        (if (order.side == Side.BUY) buys else sells).remove(order)
    }

    fun empty() = orders.isEmpty()

    fun candidates(book: DepthSnapshot): List<QueuedOrder> {
        val ask = book.asks.keys.firstOrNull()
        val bid = book.bids.keys.firstOrNull()
        return buys.takeWhile { ask != null && it.price >= ask } + sells.takeWhile { bid != null && it.price <= bid }
    }
}

@Component
class OrderMatcher(private val orders: PaperOrders, private val quotes: TradingQuotes, private val market: LiveMarket) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val books = ConcurrentHashMap<String, PairOrders>()
    private val dirty = ConcurrentHashMap.newKeySet<String>()
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val workers = Executors.newScheduledThreadPool(4)

    @Volatile private var ready = false

    @EventListener(ApplicationReadyEvent::class)
    fun start() { workers.execute(::restore) }

    @Synchronized fun restore() {
        try {
            orders.queued().forEach(::register)
            ready = true
            books.keys.forEach(::wake)
        } catch (failure: org.springframework.dao.DataAccessException) {
            if (workers.isShutdown) return
            logger.warn("미체결 주문 복원 재시도", failure)
            workers.schedule(::restore, 3, TimeUnit.SECONDS)
        }
    }

    @TransactionalEventListener
    @Synchronized fun register(order: QueuedOrder) {
        books.compute(order.pair) { pair, existing ->
            val book = existing ?: PairOrders()
            synchronized(book) { book.add(order) }
            market.subscribeDetail("open-order:$pair", pair)
            book
        }
        wake(order.pair)
    }

    @TransactionalEventListener
    @Synchronized fun remove(event: RemovedOrder) {
        books.computeIfPresent(event.pair) { pair, book ->
            synchronized(book) {
                book.remove(event)
                if (book.empty()) {
                    market.subscribeDetail("open-order:$pair", null)
                    null
                } else book
            }
        }
    }

    @EventListener
    fun changed(change: OrderBookChanged) {
        // Observe every absolute book update, even while matching a prior update.
        quotes.depth(change.pair)
        wake(change.pair)
        if (change.fxRecovered) books.keys.filter { it != change.pair }.forEach(::wake)
    }

    private fun wake(pair: String) {
        if (!ready || pair !in books.keys || workers.isShutdown) return
        dirty.add(pair)
        if (running.add(pair)) workers.execute { drain(pair) }
    }

    private fun drain(pair: String) {
        var failed = false
        try {
            while (dirty.remove(pair)) {
                val book = books[pair] ?: break
                val depth = quotes.depth(pair) ?: break
                for (order in synchronized(book) { book.candidates(depth) }) {
                    if (!orders.match(order)) remove(RemovedOrder(order.member, order.id, pair))
                }
            }
        } catch (failure: RuntimeException) {
            logger.warn("{} 미체결 주문 재처리 예정", pair, failure)
            failed = true
        } finally {
            running.remove(pair)
            if (!workers.isShutdown) {
                if (failed) workers.schedule({ wake(pair) }, 1, TimeUnit.SECONDS)
                else if (pair in dirty) wake(pair)
            }
        }
    }

    @PreDestroy fun stop() { workers.shutdownNow() }
}
