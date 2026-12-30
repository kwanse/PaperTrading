package com.papertrading.exchange

import com.papertrading.market.*
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

fun epochMillis(value: Long): Long = if (value >= 100_000_000_000_000L) value / 1000 else value

fun binanceBar(row: JsonNode): Bar = Bar(
    epochMillis(row[0].asLong()), row[1].asString().toBigDecimal(), row[2].asString().toBigDecimal(),
    row[3].asString().toBigDecimal(), row[4].asString().toBigDecimal(), row[5].asString().toBigDecimal(),
    row[7].asString().toBigDecimal(),
)

fun archiveBar(line: String): Bar? {
    val fields = line.split(',')
    if (fields.first() == "open_time") return null
    require(fields.size >= 8) { "바이낸스 아카이브 열이 부족합니다" }
    return Bar(epochMillis(fields[0].toLong()), fields[1].toBigDecimal(), fields[2].toBigDecimal(),
        fields[3].toBigDecimal(), fields[4].toBigDecimal(), fields[5].toBigDecimal(), fields[7].toBigDecimal())
}

@Component
class ExchangeRest(private val client: HttpClient, private val mapper: ObjectMapper) {
    private val binanceGate = RequestGate(150)

    fun activeSymbols(): List<String> {
        val result = get("https://data-api.binance.vision/api/v3/exchangeInfo" +
            "?permissions=SPOT&symbolStatus=TRADING&showPermissionSets=false", binanceGate)
        return activeUsdtSymbols(result)
    }

    fun tickers(): JsonNode = get("https://data-api.binance.vision/api/v3/ticker/24hr", binanceGate)

    fun candles(symbol: String, range: LongRange, limit: Int = 1000): List<Bar> {
        val url = "https://data-api.binance.vision/api/v3/klines?symbol=$symbol&interval=1s" +
            "&startTime=${range.first}&endTime=${range.last}&limit=$limit"
        return get(url, binanceGate).values().map(::binanceBar)
    }

    fun trades(symbol: String): JsonNode = get(
        "https://data-api.binance.vision/api/v3/trades?symbol=$symbol&limit=100", binanceGate,
    )

    private fun get(url: String, gate: RequestGate): JsonNode {
        gate.await()
        val request = HttpRequest.newBuilder(URI.create(URI.create(url).toASCIIString())).timeout(Duration.ofSeconds(20)).GET().build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 429 || response.statusCode() == 418) {
            val seconds = response.headers().firstValue("Retry-After").orElse("60").toLongOrNull() ?: 60
            gate.defer(seconds * 1000)
        }
        check(response.statusCode() == 200) { "거래소 REST HTTP ${response.statusCode()}: ${request.uri().host}" }
        return mapper.reader().with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .readTree(response.body())
    }
}

class RequestGate(private val intervalMillis: Long) {
    private var next = 0L
    @Synchronized fun await() {
        val delay = next - System.currentTimeMillis()
        if (delay > 0) Thread.sleep(delay)
        next = System.currentTimeMillis() + intervalMillis
    }
    @Synchronized fun defer(delay: Long) { next = System.currentTimeMillis() + delay }
}

internal fun activeUsdtSymbols(exchange: JsonNode): List<String> = exchange.required("symbols")
    .filter { it["quoteAsset"].asString() == "USDT" && it["status"].asString() == "TRADING"
        && it["isSpotTradingAllowed"].asBoolean() }
    .map { it["symbol"].asString().also { symbol -> require(com.papertrading.isUsdtSymbol(symbol)) } }
    .distinct().sorted().also { check(it.isNotEmpty()) { "활성 USDT 현물 목록이 비어 있습니다" } }
