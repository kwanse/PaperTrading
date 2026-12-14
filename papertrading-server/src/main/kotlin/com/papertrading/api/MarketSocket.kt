package com.papertrading.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.CandleDayPublished
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.web.socket.*
import org.springframework.web.socket.config.annotation.*
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
import org.springframework.web.socket.handler.TextWebSocketHandler
import java.math.BigDecimal
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import jakarta.annotation.PreDestroy

data class Subscription(val symbol: String? = null, val currency: String = "USDT", val interval: String = "1H")

@Component
class MarketSocket(
    private val queries: MarketQueries,
    private val mapper: ObjectMapper,
    private val live: LiveMarket,
    private val clock: Clock,
) : TextWebSocketHandler() {
    private class Client(val session: WebSocketSession) {
        @Volatile var subscription: Subscription? = null
        @Volatile var closing: CloseStatus? = null
        val pending = ArrayBlockingQueue<(Client) -> Unit>(128)
        var previous = mutableMapOf<Long, Bar>()
        var lastTrade: Trade? = null
        var rate: Rate? = null
        var sequence = 0L
        var candleDay: Long? = null
        val opened = System.nanoTime()
    }
    private val clients = ConcurrentHashMap<String, Client>()
    private val logger = LoggerFactory.getLogger(javaClass)
    private val sender = Executors.newVirtualThreadPerTaskExecutor()

    @Synchronized override fun afterConnectionEstablished(session: WebSocketSession) {
        if (clients.size >= 500) { session.close(CloseStatus.SERVICE_OVERLOAD); return }
        session.textMessageSizeLimit = 2048
        val client = Client(ConcurrentWebSocketSessionDecorator(session, 2000, 262144))
        clients[session.id] = client
        sender.execute { drain(client) }
    }

    @Synchronized override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val client = clients[session.id] ?: return
        try {
            val request = mapper.readValue(message.payload, Subscription::class.java)
            val currency = QuoteCurrency.valueOf(request.currency)
            require(currency == QuoteCurrency.USDT)
            val interval = Interval.parse(request.interval)
            if (request.symbol != null && queries.symbols().isEmpty()) {
                session.close(CloseStatus.SERVICE_OVERLOAD)
                return
            }
            request.symbol?.let { queries.validate(CandleKey(it, currency, interval)) }
            client.pending.clear()
            client.subscription = request
            live.subscribeDetail(session.id, request.symbol)
            enqueue(client, prepare(request, MarketChange(), initial = true))
        } catch (failure: Exception) {
            client.pending.clear()
            client.subscription = null
            enqueue(client) {
                write(it, mapOf("type" to "error", "message" to "구독 종목·통화·캔들 간격을 확인해 주세요."))
                it.closing = CloseStatus.BAD_DATA
            }
        }
    }

    @EventListener
    @Synchronized fun publish(change: MarketChange) = broadcast(change)

    @EventListener(CandleDayPublished::class)
    @Synchronized fun refreshCandleHistory() {
        queries.invalidateRecentCandles()
        broadcast(MarketChange(), initial = true)
    }

    private fun broadcast(change: MarketChange, initial: Boolean = false) {
        val deliveries = mutableMapOf<Subscription, (Client) -> Unit>()
        for (client in clients.values) {
            val request = client.subscription ?: continue
            if (client.closing != null || !change.includes(request.symbol)) continue
            if (initial && request.symbol == null) continue
            val delivery = deliveries.getOrPut(request) { prepare(request, change, initial) }
            // Each overview replaces the entire list, including the first frame after subscribing.
            if (request.symbol == null) client.pending.clear()
            if (!client.pending.offer(delivery)) {
                // The replacement includes the accumulated OHLC and volume of every intervening trade.
                client.pending.clear()
                enqueue(client, prepare(request, MarketChange(), initial = true))
            }
        }
    }

    private fun prepare(request: Subscription, change: MarketChange, initial: Boolean = false): (Client) -> Unit {
        val currency = QuoteCurrency.valueOf(request.currency)
        val symbol = request.symbol
        if (symbol == null) {
            val overview = lazy { queries.overview(currency) }
            return { write(it, mapOf("type" to "overview", "payload" to overview.value)) }
        }
        val key = CandleKey(symbol, currency, Interval.parse(request.interval))
        val rate = live.rate()
        val captured = queries.captureSnapshot(key, rate)
        val advance = change.advance
        val day = Interval.DAY.start(clock.millis())
        return { client ->
            val reset = initial || client.candleDay != day
            if (reset || advance == null || !sendTrade(client, key, advance, rate)) {
                sendDetail(client, captured.value, reset)
                client.candleDay = day
            }
        }
    }

    private fun sendTrade(client: Client, key: CandleKey, advance: TradeAdvance, rate: Rate?): Boolean {
        val last = client.lastTrade ?: return false
        if (last.id != advance.previousId || (key.currency == QuoteCurrency.KRW && rate != client.rate)) return false
        val trade = advance.trade
        val time = key.interval.start(trade.time)
        val previous = client.previous[time] ?: return false
        if (previous.complete || previous.close.compareTo(last.price) != 0) return false
        val factor = if (key.currency == QuoteCurrency.USDT) BigDecimal.ONE else rate?.price ?: return false
        val price = trade.price * factor
        val bar = previous.copy(high = maxOf(previous.high, price), low = minOf(previous.low, price),
            close = price, volume = previous.volume + trade.quantity,
            quoteVolume = previous.quoteVolume + price * trade.quantity)
        val execution = trade.copy(price = price)
        val payload = mapOf("symbol" to key.symbol, "interval" to key.interval.code, "currency" to key.currency,
            "trade" to execution, "candle" to bar)
        write(client, mapOf("type" to "trade", "payload" to payload))
        client.previous[time] = bar
        client.lastTrade = execution
        return true
    }

    private fun sendDetail(client: Client, snapshot: MarketSnapshot, initial: Boolean) {
        val previous = client.previous
        val changed = if (initial) snapshot.candles else snapshot.candles.filter {
            previous[it.time] != it
        }
        val type = if (initial) "snapshot" else "update"
        write(client, mapOf("type" to type, "payload" to snapshot.copy(candles = changed)))
        client.previous = snapshot.candles.associateByTo(mutableMapOf()) { it.time }
        client.lastTrade = snapshot.trades.firstOrNull()
        client.rate = snapshot.rate
    }

    private fun enqueue(client: Client, delivery: (Client) -> Unit) {
        if (!client.pending.offer(delivery)) client.closing = CloseStatus.SERVICE_OVERLOAD
    }

    private fun drain(client: Client) {
        try {
            while (client.session.isOpen && client.closing == null) {
                val delivery = client.pending.poll(5, TimeUnit.SECONDS)
                if (delivery != null) delivery(client) else checkIdle(client)
            }
            client.closing?.let { if (client.session.isOpen) client.session.close(it) }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: Exception) {
            logger.warn("시장 WebSocket 전송 실패: {}", failure.message)
            if (client.session.isOpen) client.session.close(CloseStatus.SERVER_ERROR)
        } finally {
            remove(client.session.id)
        }
    }

    private fun checkIdle(client: Client) {
        if (client.subscription != null) write(client, mapOf("type" to "heartbeat"))
        else if (System.nanoTime() - client.opened >= TimeUnit.SECONDS.toNanos(10)) {
            client.closing = CloseStatus.POLICY_VIOLATION
        }
    }

    private fun write(client: Client, message: Map<String, Any>) {
        client.session.sendMessage(TextMessage(mapper.writeValueAsString(message + ("sequence" to ++client.sequence))))
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) { remove(session.id) }
    override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        remove(session.id)
        if (session.isOpen) session.close(CloseStatus.SERVER_ERROR)
    }

    @Synchronized private fun remove(id: String) {
        clients.remove(id)
        live.subscribeDetail(id, null)
    }

    @PreDestroy fun stop() { sender.shutdownNow() }
}

@Configuration
@EnableWebSocket
class SocketConfiguration(private val socket: MarketSocket, private val properties: MarketProperties) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(socket, "/ws/market").setAllowedOrigins(*properties.allowedOrigins.toTypedArray())
    }
}
