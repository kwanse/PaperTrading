package com.papertrading.exchange

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.Journals
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors

@Component
class ExchangeStreams(
    private val properties: MarketProperties,
    private val client: HttpClient,
    private val mapper: ObjectMapper,
    private val journals: Journals,
    private val market: LiveMarket,
    private val rest: ExchangeRest,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val recoveryExecutor = Executors.newSingleThreadExecutor()
    private val binance = Connection("Binance")
    private val upbit = Connection("Upbit")
    @Volatile private var stopped = false

    @Scheduled(fixedDelay = 1000) fun connect() {
        if (!properties.enabled || stopped) return
        val streams = properties.symbols.flatMap { symbol ->
            listOf("kline_1s", "depth20@100ms", "trade", "ticker").map { "${symbol.lowercase()}@$it" }
        }.joinToString("/")
        binance.ensure("wss://data-stream.binance.vision/stream?streams=$streams", ::binanceMessage)
        upbit.ensure("wss://api.upbit.com/websocket/v1", ::upbitMessage)
    }

    @Scheduled(fixedDelay = 20000) fun heartbeat() {
        listOf(binance, upbit).forEach { it.ping() }
    }

    private fun binanceMessage(root: JsonNode) {
        val stream = root["stream"].asText()
        val symbol = stream.substringBefore('@').uppercase()
        val state = market.symbol(symbol)
        val body = root["data"]
        when {
            stream.contains("@kline_") -> {
                val kline = body["k"]
                if (!kline["x"].asBoolean()) return
                val bar = Bar(kline["t"].asLong(), decimal(kline, "o"), decimal(kline, "h"),
                    decimal(kline, "l"), decimal(kline, "c"), decimal(kline, "v"), decimal(kline, "q"))
                journals.live.append(listOf(JournalRecord(RecordKind.CANDLE, symbol, bar,
                    Source.WEBSOCKET, body["E"].asLong())))
                state.put(bar)
            }
            stream.contains("@depth") -> state.put(Book(levels(body["bids"]), levels(body["asks"]), clock.millis()))
            stream.endsWith("@trade") -> state.put(Trade(body["t"].asText(), decimal(body, "p"),
                decimal(body, "q"), body["T"].asLong(), if (body["m"].asBoolean()) "SELL" else "BUY"))
            stream.endsWith("@ticker") -> state.put(Ticker(symbol, decimal(body, "c"), decimal(body, "h"),
                decimal(body, "l"), decimal(body, "q"), decimal(body, "P"), body["E"].asLong()))
        }
    }

    private fun upbitMessage(body: JsonNode) {
        require(body["type"]?.asText() == "candle.1s") { "업비트 캔들 응답 오류" }
        val time = LocalDateTime.parse(body["candle_date_time_utc"].asText())
            .toInstant(ZoneOffset.UTC).toEpochMilli()
        val rate = decimal(body, "trade_price")
        journals.live.append(listOf(JournalRecord(RecordKind.FX, source = Source.WEBSOCKET,
            revision = body["timestamp"].asLong(), time = time, rate = rate)))
        market.put(Rate(time, rate, clock.millis()))
        market.upbitConnected = true
    }

    private fun seedTrades() {
        properties.symbols.forEach { symbol ->
            try {
                rest.trades(symbol).forEach { row ->
                    market.symbol(symbol).seedTrade(Trade(row["id"].asText(), decimal(row, "price"),
                        decimal(row, "qty"), row["time"].asLong(),
                        if (row["isBuyerMaker"].asBoolean()) "SELL" else "BUY"), clock.millis())
                }
            } catch (failure: Exception) {
                logger.warn("{} 최근 체결 초기 조회 실패; WebSocket 체결을 계속 수신합니다", symbol, failure)
            }
        }
    }

    private fun decimal(row: JsonNode, name: String) = row[name].asText().toBigDecimal()
    private fun levels(rows: JsonNode) = rows.map { Level(it[0].asText().toBigDecimal(), it[1].asText().toBigDecimal()) }

    @PreDestroy fun close() {
        stopped = true
        binance.socket?.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown")
        upbit.socket?.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown")
        recoveryExecutor.shutdownNow()
    }

    private inner class Connection(private val name: String) {
        @Volatile var socket: WebSocket? = null
        @Volatile private var connecting = false
        @Volatile private var retryAt = 0L
        @Volatile private var lastFrame = 0L
        private var failures = 0
        @Volatile private var generation = 0L

        fun ensure(url: String, receive: (JsonNode) -> Unit) {
            if (socket != null && clock.millis() - lastFrame > 60_000) fail(IllegalStateException("heartbeat timeout"))
            if (socket != null || connecting || clock.millis() < retryAt) return
            connecting = true
            val attempt = ++generation
            client.newWebSocketBuilder().buildAsync(URI.create(url), listener(receive, attempt))
                .whenComplete { _, failure -> if (failure != null) fail(failure, attempt) }
        }

        fun ping() {
            val attempt = generation
            socket?.sendPing(ByteBuffer.wrap(byteArrayOf(1)))?.whenComplete { _, failure ->
                if (failure != null) fail(failure, attempt)
            }
        }

        private fun listener(receive: (JsonNode) -> Unit, attempt: Long) = object : WebSocket.Listener {
            private val text = StringBuilder()
            private val binary = ByteArrayOutputStream()
            override fun onOpen(webSocket: WebSocket) {
                if (stopped || attempt != generation) { webSocket.abort(); return }
                socket = webSocket
                connecting = false
                lastFrame = clock.millis()
                failures = 0
                if (name == "Upbit") {
                    market.startFxStream((clock.millis() / 1000 + 1) * 1000)
                    webSocket.sendText("""[{"ticket":"papertrading"},{"type":"candle.1s","codes":["KRW-USDT"]}]""", true)
                } else {
                    market.binanceConnected = true
                    recoveryExecutor.submit { seedTrades() }
                }
                webSocket.request(1)
            }

            override fun onText(ws: WebSocket, message: CharSequence, last: Boolean): CompletionStage<*>? {
                if (attempt != generation) return null
                text.append(message)
                if (last) { deliver(text.toString(), receive, attempt); text.setLength(0) }
                ws.request(1)
                return null
            }

            override fun onBinary(ws: WebSocket, message: ByteBuffer, last: Boolean): CompletionStage<*>? {
                if (attempt != generation) return null
                val bytes = ByteArray(message.remaining())
                message.get(bytes)
                binary.write(bytes)
                if (last) { deliver(binary.toString(Charsets.UTF_8), receive, attempt); binary.reset() }
                ws.request(1)
                return null
            }

            override fun onPing(ws: WebSocket, message: ByteBuffer): CompletionStage<*> {
                if (attempt != generation) return CompletableFuture.completedFuture(null)
                lastFrame = clock.millis()
                ws.request(1)
                return ws.sendPong(message)
            }

            override fun onPong(ws: WebSocket, message: ByteBuffer): CompletionStage<*>? {
                if (attempt != generation) return null
                lastFrame = clock.millis()
                ws.request(1)
                return null
            }

            override fun onClose(ws: WebSocket, code: Int, reason: String): CompletionStage<*>? {
                fail(IllegalStateException("WebSocket closed: $code $reason"), attempt)
                return CompletableFuture.completedFuture(null)
            }
            override fun onError(ws: WebSocket, error: Throwable) { fail(error, attempt) }
        }

        private fun deliver(message: String, receive: (JsonNode) -> Unit, attempt: Long) {
            try {
                lastFrame = clock.millis()
                receive(mapper.readTree(message))
            } catch (failure: Exception) { fail(failure, attempt) }
        }

        @Synchronized private fun fail(failure: Throwable, attempt: Long = generation) {
            if (attempt != generation) return
            generation += 1
            socket?.abort()
            socket = null
            connecting = false
            failures = minOf(failures + 1, 6)
            retryAt = clock.millis() + (1000L shl failures) + (0..1000).random()
            if (name == "Upbit") market.upbitConnected = false else market.disconnected()
            logger.warn("{} 스트림 중단; REST로 누락 구간을 복구하며 재연결합니다: {}", name, failure.message)
        }
    }
}
