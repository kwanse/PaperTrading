package com.papertrading.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.market.*
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.socket.*
import org.springframework.web.socket.config.annotation.*
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
import org.springframework.web.socket.handler.TextWebSocketHandler
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import jakarta.annotation.PreDestroy

data class Subscription(val symbol: String? = null, val currency: String = "USDT", val interval: String = "1H")

@Component
class MarketSocket(private val queries: MarketQueries, private val mapper: ObjectMapper) : TextWebSocketHandler() {
    private class Client(val session: WebSocketSession) {
        var subscription: Subscription? = null
        var previous: Map<Long, Bar>? = null
        var sequence = 0L
        val opened = System.currentTimeMillis()
        val sending = AtomicBoolean()
    }
    private val clients = ConcurrentHashMap<String, Client>()
    private val logger = LoggerFactory.getLogger(javaClass)
    private val sender = Executors.newVirtualThreadPerTaskExecutor()

    override fun afterConnectionEstablished(session: WebSocketSession) {
        if (clients.size >= 500) { session.close(CloseStatus.SERVICE_OVERLOAD); return }
        session.textMessageSizeLimit = 2048
        clients[session.id] = Client(ConcurrentWebSocketSessionDecorator(session, 2000, 262144))
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val client = clients[session.id] ?: return
        try {
            val request = mapper.readValue(message.payload, Subscription::class.java)
            val currency = QuoteCurrency.valueOf(request.currency)
            val interval = Interval.parse(request.interval)
            request.symbol?.let { queries.validate(CandleKey(it, currency, interval)) }
            synchronized(client) {
                client.subscription = request
                client.previous = null
            }
        } catch (failure: Exception) {
            session.sendMessage(TextMessage(mapper.writeValueAsString(mapOf("type" to "error",
                "message" to "구독 종목·통화·캔들 간격을 확인해 주세요."))))
            session.close(CloseStatus.BAD_DATA)
        }
    }

    @Scheduled(fixedDelay = 250) fun publish() {
        clients.values.forEach { client ->
            if (!client.sending.compareAndSet(false, true)) return@forEach
            sender.submit {
                try {
                    synchronized(client) { send(client) }
                } catch (failure: Exception) {
                    logger.warn("시장 WebSocket 전송 실패: {}", failure.message)
                    clients.remove(client.session.id)
                    if (client.session.isOpen) client.session.close(CloseStatus.SERVER_ERROR)
                } finally {
                    client.sending.set(false)
                }
            }
        }
    }

    private fun send(client: Client) {
        val subscription = client.subscription
        if (subscription == null) {
            if (System.currentTimeMillis() - client.opened > 10000) client.session.close(CloseStatus.POLICY_VIOLATION)
            return
        }
        val currency = QuoteCurrency.valueOf(subscription.currency)
        val symbol = subscription.symbol
        if (symbol == null) {
            val overview = queries.overview(currency)
            write(client, mapOf("type" to "overview", "payload" to overview))
            return
        }
        val key = CandleKey(symbol, currency, Interval.parse(subscription.interval))
        val snapshot = queries.snapshot(key)
        val previous = client.previous
        val changed = if (previous == null) snapshot.candles else snapshot.candles.filter { previous[it.time] != it }
        val type = if (previous == null) "snapshot" else "update"
        write(client, mapOf("type" to type, "payload" to snapshot.copy(candles = changed)))
        client.previous = snapshot.candles.associateBy { it.time }
    }

    private fun write(client: Client, message: Map<String, Any>) {
        client.session.sendMessage(TextMessage(mapper.writeValueAsString(message + ("sequence" to ++client.sequence))))
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) { clients.remove(session.id) }
    override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        clients.remove(session.id)
        if (session.isOpen) session.close(CloseStatus.SERVER_ERROR)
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
