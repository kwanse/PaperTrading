package com.papertrading.market

import com.papertrading.api.MarketSocket
import com.papertrading.exchange.ExchangeStreams
import com.papertrading.storage.CandleDayPublished
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationEventPublisher
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.file.Path
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = [
    "market.enabled=false", "market.symbols=BTCUSDT,ETHUSDT", "market.daily-archive=false",
    "spring.flyway.enabled=false",
])
@DirtiesContext
class MarketSocketTest {
    companion object {
        @TempDir @JvmStatic lateinit var directory: Path

        @DynamicPropertySource @JvmStatic fun properties(registry: DynamicPropertyRegistry) {
            registry.add("market.candle-path") { directory.resolve("candles").toString() }
            registry.add("market.journal-path") { directory.resolve("journal").toString() }
        }
    }

    @LocalServerPort private var port = 0
    @Autowired lateinit var handler: MarketSocket
    @Autowired lateinit var streams: ExchangeStreams
    @Autowired lateinit var mapper: ObjectMapper
    @Autowired lateinit var events: ApplicationEventPublisher

    @Test fun `a connected chart receives a fresh snapshot when recovered history is published`() {
        val inbox = Inbox()
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port/ws/market"), inbox).join()
        try {
            socket.sendText("""{"symbol":"BTCUSDT","interval":"1H"}""", true).join()
            val initial = inbox.next()
            events.publishEvent(CandleDayPublished(0))
            val refresh = inbox.next()
            assertThat(refresh["type"].asString()).isEqualTo("snapshot")
            assertThat(refresh["payload"]["symbol"].asString()).isEqualTo("BTCUSDT")
            assertThat(refresh["sequence"].asLong()).isGreaterThan(initial["sequence"].asLong())
        } finally {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join()
        }
    }

    @Test fun `overview sends every symbol and keeps unchanged quotes in subsequent frames`() {
        val inbox = Inbox()
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port/ws/market"), inbox).join()
        try {
            socket.sendText("""{"currency":"USDT"}""", true).join()
            val symbols = inbox.next()["payload"]["symbols"].values().map { it.asString() }
            assertThat(symbols).containsExactly("BTCUSDT", "ETHUSDT")
            val btc = mapOf("s" to "BTCUSDT", "E" to 100, "o" to "10", "c" to "12",
                "h" to "15", "l" to "8", "q" to "120")
            val eth = btc + mapOf("s" to "ETHUSDT", "c" to "11")
            fun receiveBatch(rows: List<Map<String, Any>>): JsonNode {
                streams.binanceMessage(mapper.valueToTree(mapOf("stream" to "!miniTicker@arr", "data" to rows)))
                val frame = inbox.next()
                assertThat(frame["type"].asString()).isEqualTo("overview")
                return frame["payload"]["tickers"]
            }
            assertThat(receiveBatch(listOf(btc, eth)).size()).isEqualTo(2)
            val latest = receiveBatch(listOf(btc + mapOf("E" to 101, "c" to "14")))
                .associateBy { it["symbol"].asString() }
            assertThat(latest.getValue("BTCUSDT")["price"].asInt()).isEqualTo(14)
            assertThat(latest.getValue("ETHUSDT")["price"].asInt()).isEqualTo(11)
        } finally {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join()
        }
    }

    @Test fun `a burst of exchange trades pushes each candle revision in order to its subscriber`() {
        val inbox = Inbox()
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port/ws/market"), inbox).join()
        try {
            socket.sendText("""{"symbol":"BTCUSDT","currency":"USDT","interval":"15m"}""", true).join()
            assertThat(inbox.next()["type"].asString()).isEqualTo("snapshot")
            val second = Interval.SECOND.start(System.currentTimeMillis())
            trade("ETHUSDT", 1, 99, second)
            val prices = listOf(10, 14, 11)
            prices.forEachIndexed { index, price -> trade("BTCUSDT", index + 1, price, second) }
            for ((index, price) in prices.withIndex()) {
                val message = inbox.next()
                val compact = index > 0
                assertThat(message["type"].asString()).isEqualTo(if (compact) "trade" else "update")
                assertThat(message["sequence"].asInt()).isEqualTo(index + 2)
                val frame = message["payload"]
                val trade = if (compact) frame["trade"] else frame["trades"][0]
                assertThat(trade["price"].asInt()).isEqualTo(price)
                val candle = if (compact) frame["candle"] else frame["candles"].single()
                assertThat(candle["close"].asInt()).isEqualTo(price)
                assertThat(candle["volume"].asInt()).isEqualTo(index + 1)
                assertThat(candle["time"].asLong()).isEqualTo(Interval.FIFTEEN_MINUTES.start(second))
            }
        } finally {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join()
        }
    }

    @Test fun `a stalled subscriber catches up with a snapshot containing all intervening trades`() {
        val session = Mockito.mock(WebSocketSession::class.java)
        Mockito.`when`(session.id).thenReturn("slow-client")
        Mockito.`when`(session.isOpen).thenReturn(true)
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sent = LinkedBlockingQueue<JsonNode>()
        Mockito.doAnswer { invocation ->
            writing.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            sent.add(mapper.readTree(invocation.getArgument<TextMessage>(0).payload))
            null
        }.`when`(session).sendMessage(Mockito.any())
        handler.afterConnectionEstablished(session)
        try {
            handler.handleMessage(session, TextMessage("""{"symbol":"ETHUSDT","interval":"1s"}"""))
            check(writing.await(3, TimeUnit.SECONDS))
            val second = Interval.SECOND.start(System.currentTimeMillis()) + 1000
            for (i in 1..300) trade("ETHUSDT", 1000 + i, i, second)
            release.countDown()
            assertThat(sent.poll(3, TimeUnit.SECONDS)["type"].asString()).isEqualTo("snapshot")
            val recovery = sent.poll(3, TimeUnit.SECONDS)
            assertThat(recovery["type"].asString()).isEqualTo("snapshot")
            var bar = recovery["payload"]["candles"].last()
            while (bar["close"].asInt() < 300) {
                val next = checkNotNull(sent.poll(3, TimeUnit.SECONDS))["payload"]
                bar = next["candle"] ?: next["candles"].last()
            }
            assertThat(bar["volume"].asInt()).isEqualTo(300)
            assertThat(bar["low"].asInt()).isEqualTo(1)
            assertThat(bar["high"].asInt()).isEqualTo(300)
        } finally {
            release.countDown()
            Mockito.`when`(session.isOpen).thenReturn(false)
            handler.afterConnectionClosed(session, CloseStatus.NORMAL)
        }
    }

    private fun trade(symbol: String, id: Int, price: Int, second: Long) {
        val row = mapOf("t" to id, "p" to price, "q" to 1, "T" to second + id % 1000, "m" to false)
        val message = mapOf("stream" to "${symbol.lowercase()}@trade", "data" to row)
        streams.binanceMessage(mapper.valueToTree(message))
    }

    private inner class Inbox : WebSocket.Listener {
        private val messages = LinkedBlockingQueue<String>()
        private val message = StringBuilder()

        override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            message.append(data)
            if (last) {
                messages.add(message.toString())
                message.setLength(0)
            }
            ws.request(1)
            return null
        }

        fun next(): JsonNode = mapper.readTree(checkNotNull(messages.poll(3, TimeUnit.SECONDS)) {
            "No market WebSocket frame arrived"
        })
    }
}
