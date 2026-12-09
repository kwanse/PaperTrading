package com.papertrading.exchange

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.Journals
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.math.RoundingMode
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@Component
class ExchangeStreams(
    private val properties: MarketProperties,
    private val catalog: MarketCatalog,
    private val client: HttpClient,
    private val mapper: ObjectMapper,
    private val journals: Journals,
    private val market: LiveMarket,
    private val rest: ExchangeRest,
    private val clock: Clock,
    private val events: ApplicationEventPublisher,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val exchangeReader = mapper.reader().with(
        com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS
    )
    private val recoveryExecutor = Executors.newSingleThreadExecutor()
    private val connections = ConcurrentHashMap<StreamGroup, Connection>()
    private val upbit = Connection()
    private var nextBinanceConnect = 0L
    private var nextTickerSeed = 0L
    private var seededSymbols = emptyList<String>()
    @Volatile private var stopped = false

    @Scheduled(fixedDelay = 1000) fun connect() {
        if (!properties.enabled || stopped) return
        upbit.ensure("wss://api.upbit.com/websocket/v1", ::upbitMessage)
        upbit.updateWonSubscriptions()
        val groups = streamGroups(catalog.symbols, market.detailSymbols().filter(catalog::contains))
        connections.keys.filter { it !in groups }.forEach { connections.remove(it)?.retire() }
        groups.forEach { group ->
            val connection = connections.computeIfAbsent(group) { Connection(it) }
            connection.ensure(group.url(), ::binanceMessage)
        }
        val connected = groups.any { it.marketTickers && connections[it]?.socket != null }
        if (market.binanceConnected != connected) {
            market.binanceConnected = connected
            events.publishEvent(MarketChange())
        }
    }

    @Scheduled(fixedDelay = 20000) fun heartbeat() {
        upbit.ping()
        connections.values.forEach { it.ping() }
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 1500) fun seedTickers() {
        val symbols = catalog.symbols
        if (!properties.enabled || symbols.isEmpty()) return
        if (symbols == seededSymbols && clock.millis() < nextTickerSeed) return
        seededSymbols = symbols
        nextTickerSeed = clock.millis() + 60000
        rest.tickers().forEach { row ->
            val symbol = row["symbol"].asText()
            if (catalog.contains(symbol)) {
                market.symbol(symbol).put(Ticker(symbol, decimal(row, "lastPrice"), decimal(row, "highPrice"),
                    decimal(row, "lowPrice"), decimal(row, "quoteVolume"), decimal(row, "priceChangePercent"),
                    row["closeTime"].asLong()))
            }
        }
        events.publishEvent(MarketChange())
    }

    internal fun binanceMessage(root: JsonNode) {
        val stream = root["stream"]?.asText() ?: return
        if (stream == MARKET_TICKERS) {
            updateMarketTickers(root.required("data"))
            return
        }
        val symbol = stream.substringBefore('@').uppercase()
        if (!catalog.contains(symbol)) return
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
            stream.contains("@depth") -> {
                state.put(Book(levels(body["bids"]), levels(body["asks"]), clock.millis()))
                events.publishEvent(OrderBookChanged(symbol))
            }
            stream.endsWith("@trade") -> {
                val trade = Trade(body["t"].asText(), decimal(body, "p"), decimal(body, "q"),
                    body["T"].asLong(), if (body["m"].asBoolean()) "SELL" else "BUY")
                events.publishEvent(MarketChange(symbol, advance = state.put(trade)))
                return
            }
            else -> return
        }
        events.publishEvent(MarketChange(symbol))
    }

    private fun updateMarketTickers(rows: JsonNode) {
        val updated = mutableSetOf<String>()
        for (row in rows) {
            val symbol = row.required("s").asText()
            if (!catalog.contains(symbol)) continue
            val open = decimal(row, "o")
            if (open.signum() <= 0) continue
            val price = decimal(row, "c")
            val change = (price - open).movePointRight(2).divide(open, 3, RoundingMode.HALF_UP)
            market.symbol(symbol).put(Ticker(symbol, price, decimal(row, "h"), decimal(row, "l"),
                decimal(row, "q"), change, row.required("E").asLong()))
            updated += symbol
        }
        if (updated.isNotEmpty()) events.publishEvent(MarketChange(tickers = updated))
    }

    internal fun upbitMessage(body: JsonNode) {
        val pair = body.required("code").asText()
        val state = market.symbol(pair)
        market.upbitConnected = true
        when (body.required("type").asText()) {
            "orderbook" -> {
                val units = body.required("orderbook_units")
                val book = Book(
                    units.map { Level(decimal(it, "bid_price"), decimal(it, "bid_size")) },
                    units.map { Level(decimal(it, "ask_price"), decimal(it, "ask_size")) },
                    minOf(body.required("timestamp").asLong(), clock.millis()), clock.millis(),
                )
                state.put(book)
                val previous = if (pair == "KRW-USDT") market.fxBook() else null
                if (pair == "KRW-USDT") market.putFxBook(book)
                val fxRecovered = pair == "KRW-USDT" && (previous == null || book.time - previous.time > 10_000)
                events.publishEvent(OrderBookChanged(pair, fxRecovered))
            }
            "ticker" -> state.put(Ticker(pair, decimal(body, "trade_price"), decimal(body, "high_price"),
                decimal(body, "low_price"), decimal(body, "acc_trade_price_24h"),
                decimal(body, "signed_change_rate").movePointRight(2), body.required("timestamp").asLong()))
            "trade" -> state.put(Trade(body.required("sequential_id").asText(), decimal(body, "trade_price"),
                decimal(body, "trade_volume"), body.required("trade_timestamp").asLong(),
                if (body.required("ask_bid").asText() == "BID") "BUY" else "SELL"))
            "candle.1s" -> if (pair == "KRW-USDT") updateRate(body)
            else -> return
        }
        if (body.required("type").asText() != "candle.1s") events.publishEvent(MarketChange(pair))
    }

    private fun updateRate(body: JsonNode) {
        val time = LocalDateTime.parse(body["candle_date_time_utc"].asText())
            .toInstant(ZoneOffset.UTC).toEpochMilli()
        val rate = decimal(body, "trade_price")
        journals.live.append(listOf(JournalRecord(RecordKind.FX, source = Source.WEBSOCKET,
            revision = body["timestamp"].asLong(), time = time, rate = rate)))
        market.put(Rate(time, rate, clock.millis()))
        market.upbitConnected = true
        events.publishEvent(MarketChange())
    }

    private fun seedTrades(group: StreamGroup, connection: Connection, attempt: Long) {
        group.symbols.forEach { symbol ->
            if (!connection.isCurrent(attempt)) return
            try {
                val rows = rest.trades(symbol)
                if (!connection.isCurrent(attempt)) return
                rows.forEach { row ->
                    market.symbol(symbol).seedTrade(Trade(row["id"].asText(), decimal(row, "price"),
                        decimal(row, "qty"), row["time"].asLong(),
                        if (row["isBuyerMaker"].asBoolean()) "SELL" else "BUY"), clock.millis())
                }
                events.publishEvent(MarketChange(symbol))
            } catch (failure: Exception) {
                logger.warn("{} 최근 체결 초기 조회 실패; WebSocket 체결을 계속 수신합니다", symbol, failure)
            }
        }
    }

    private fun decimal(row: JsonNode, name: String) = row[name].asText().toBigDecimal()
    private fun levels(rows: JsonNode) = rows.map { Level(it[0].asText().toBigDecimal(), it[1].asText().toBigDecimal()) }

    @PreDestroy fun close() {
        stopped = true
        connections.values.forEach { it.retire() }
        upbit.retire()
        recoveryExecutor.shutdownNow()
    }

    private inner class Connection(private val group: StreamGroup? = null) {
        private val name = if (group == null) "Upbit" else "Binance"
        @Volatile var socket: WebSocket? = null
        @Volatile private var connecting = false
        @Volatile private var retryAt = 0L
        @Volatile private var lastFrame = 0L
        private var failures = 0
        @Volatile private var generation = 0L

        fun isCurrent(attempt: Long) = !stopped && generation == attempt

        @Synchronized fun retire() {
            generation++
            socket?.abort()
            socket = null
            clearDetail()
        }

        private var wonDetail = emptyList<String>()
        private var wonTickers = emptySet<String>()

        @Synchronized fun updateWonSubscriptions() {
            val ws = socket ?: return
            val tickers = catalog.wonNames.keys
            val details = (market.detailSymbols().filter { it in tickers } + "KRW-USDT").distinct().sorted()
            if (details == wonDetail && tickers == wonTickers) return
            (wonDetail - details.toSet()).forEach { market.symbol(it).clearDetail() }
            wonDetail = details
            wonTickers = tickers
            val subscriptions = listOf(mapOf("ticket" to "papertrading"),
                mapOf("type" to "candle.1s", "codes" to listOf("KRW-USDT")),
                mapOf("type" to "ticker", "codes" to tickers), mapOf("type" to "trade", "codes" to details),
                mapOf("type" to "orderbook", "codes" to details))
            val attempt = generation
            ws.sendText(mapper.writeValueAsString(subscriptions), true).whenComplete { _, error ->
                if (error != null) fail(error, attempt)
            }
        }

        private fun clearDetail() {
            if (group == null) {
                wonDetail.forEach { market.symbol(it).clearDetail() }
                wonDetail = emptyList()
                wonTickers = emptySet()
                market.disconnectFx()
            }
            if (group?.detail == true) group.symbols.forEach {
                market.symbol(it).clearDetail()
                events.publishEvent(MarketChange(it))
            }
        }

        @Synchronized fun ensure(url: String, receive: (JsonNode) -> Unit) {
            if (socket != null && clock.millis() - lastFrame > 60_000) fail(IllegalStateException("heartbeat timeout"))
            if (socket != null || connecting || clock.millis() < retryAt) return
            if (group != null) {
                if (clock.millis() < nextBinanceConnect) return
                nextBinanceConnect = clock.millis() + 1250
            }
            connecting = true
            val attempt = ++generation
            client.newWebSocketBuilder().buildAsync(URI.create(URI.create(url).toASCIIString()), listener(receive, attempt))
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
                if (group == null) {
                    market.startFxStream((clock.millis() / 1000 + 1) * 1000)
                    updateWonSubscriptions()
                } else if (group.detail) {
                    recoveryExecutor.submit { seedTrades(group, this@Connection, attempt) }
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

        @Synchronized private fun deliver(message: String, receive: (JsonNode) -> Unit, attempt: Long) {
            if (!isCurrent(attempt)) return
            try {
                lastFrame = clock.millis()
                receive(exchangeReader.readTree(message))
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
            if (group == null) market.disconnectFx()
            if (group?.marketTickers == true) market.binanceConnected = false
            clearDetail()
            if (group?.detail != true) events.publishEvent(MarketChange())
            logger.warn("{} 스트림 중단; REST로 누락 구간을 복구하며 재연결합니다: {}", name, failure.message)
        }
    }
}

private const val MARKET_TICKERS = "!miniTicker@arr"

internal data class StreamGroup(val symbols: List<String>, val detail: Boolean, val marketTickers: Boolean = false) {
    fun url(): String {
        val base = "wss://data-stream.binance.vision/stream?streams="
        if (marketTickers) return base + MARKET_TICKERS
        val suffixes = if (detail) listOf("depth20@100ms", "trade") else listOf("kline_1s")
        val streams = symbols.flatMap { symbol -> suffixes.map { "${symbol.lowercase()}@$it" } }
        return base + streams.joinToString("/")
    }
}

internal fun streamGroups(symbols: List<String>, details: List<String>): List<StreamGroup> {
    if (symbols.isEmpty()) return emptyList()
    return listOf(StreamGroup(emptyList(), detail = false, marketTickers = true)) +
        details.chunked(40).map { StreamGroup(it, detail = true) } +
        symbols.chunked(40).map { StreamGroup(it, detail = false) }
}
