package com.papertrading.market

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.exchange.ExchangeStreams
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.file.Path
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = [
    "market.enabled=false", "market.symbols=BTCUSDT,ETHUSDT", "market.daily-archive=false",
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
    @Autowired lateinit var streams: ExchangeStreams
    @Autowired lateinit var mapper: ObjectMapper

    @Test fun `overview sends every symbol and keeps unchanged quotes in subsequent frames`() {
        val inbox = Inbox()
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port/ws/market"), inbox).join()
        try {
            socket.sendText("""{"currency":"USDT"}""", true).join()
            val symbols = inbox.next()["payload"]["symbols"].map { it.asText() }
            assertThat(symbols).containsExactly("BTCUSDT", "ETHUSDT")
            val btc = mapOf("s" to "BTCUSDT", "E" to 100, "o" to "10", "c" to "12",
                "h" to "15", "l" to "8", "q" to "120")
            val eth = btc + mapOf("s" to "ETHUSDT", "c" to "11")
            fun receiveBatch(rows: List<Map<String, Any>>): JsonNode {
                streams.binanceMessage(mapper.valueToTree(mapOf("stream" to "!miniTicker@arr", "data" to rows)))
                val frame = inbox.next()
                assertThat(frame["type"].asText()).isEqualTo("overview")
                return frame["payload"]["tickers"]
            }
            assertThat(receiveBatch(listOf(btc, eth)).size()).isEqualTo(2)
            val latest = receiveBatch(listOf(btc + mapOf("E" to 101, "c" to "14"))).associateBy { it["symbol"].asText() }
            assertThat(latest.getValue("BTCUSDT")["price"].asInt()).isEqualTo(14)
            assertThat(latest.getValue("ETHUSDT")["price"].asInt()).isEqualTo(11)
        } finally {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join()
        }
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
