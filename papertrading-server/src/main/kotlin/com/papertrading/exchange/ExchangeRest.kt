package com.papertrading.exchange

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.market.*
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

fun epochMillis(value: Long): Long = if (value >= 100_000_000_000_000L) value / 1000 else value

fun binanceBar(row: JsonNode): Bar = Bar(
    epochMillis(row[0].asLong()), row[1].asText().toBigDecimal(), row[2].asText().toBigDecimal(),
    row[3].asText().toBigDecimal(), row[4].asText().toBigDecimal(), row[5].asText().toBigDecimal(),
    row[7].asText().toBigDecimal(),
)

fun archiveBar(line: String): Bar? {
    val fields = line.split(',')
    if (fields.first() == "open_time") return null
    require(fields.size >= 8) { "바이낸스 아카이브 열이 부족합니다" }
    return Bar(epochMillis(fields[0].toLong()), fields[1].toBigDecimal(), fields[2].toBigDecimal(),
        fields[3].toBigDecimal(), fields[4].toBigDecimal(), fields[5].toBigDecimal(), fields[7].toBigDecimal())
}

@Component
class ExchangeRest(private val client: HttpClient, private val mapper: ObjectMapper, private val clock: Clock) {
    private val binanceGate = RequestGate(150)
    private val upbitGate = RequestGate(160)

    fun activeSymbols(): List<String> {
        val result = get("https://data-api.binance.vision/api/v3/exchangeInfo" +
            "?permissions=SPOT&symbolStatus=TRADING&showPermissionSets=false", binanceGate)
        return activeUsdtSymbols(result)
    }

    fun tickers(): JsonNode = get("https://data-api.binance.vision/api/v3/ticker/24hr", binanceGate)

    fun candles(symbol: String, range: LongRange, limit: Int = 1000): List<Bar> {
        val url = "https://data-api.binance.vision/api/v3/klines?symbol=$symbol&interval=1s" +
            "&startTime=${range.first}&endTime=${range.last}&limit=$limit"
        return get(url, binanceGate).map(::binanceBar)
    }

    fun trades(symbol: String): JsonNode = get(
        "https://data-api.binance.vision/api/v3/trades?symbol=$symbol&limit=100", binanceGate,
    )

    fun rates(before: Long): List<JournalRecord> {
        val to = Instant.ofEpochMilli(before).toString()
        return get("https://api.upbit.com/v1/candles/seconds?market=KRW-USDT&count=200&to=$to", upbitGate)
            .map { row ->
                JournalRecord(RecordKind.FX, source = Source.REST, revision = clock.millis(),
                    time = LocalDateTime.parse(row["candle_date_time_utc"].asText())
                        .toInstant(ZoneOffset.UTC).toEpochMilli(),
                    rate = row["trade_price"].asText().toBigDecimal())
            }.sortedBy { it.time }
    }

    private fun get(url: String, gate: RequestGate): JsonNode {
        gate.await()
        val request = HttpRequest.newBuilder(URI.create(URI.create(url).toASCIIString())).timeout(Duration.ofSeconds(20)).GET().build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 429 || response.statusCode() == 418) {
            val seconds = response.headers().firstValue("Retry-After").orElse("60").toLongOrNull() ?: 60
            gate.defer(seconds * 1000)
        }
        check(response.statusCode() == 200) { "거래소 REST HTTP ${response.statusCode()}: ${request.uri().host}" }
        return mapper.readTree(response.body())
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
    .filter { it["quoteAsset"].asText() == "USDT" && it["status"].asText() == "TRADING"
        && it["isSpotTradingAllowed"].asBoolean() }
    .map { it["symbol"].asText().also { symbol -> require(com.papertrading.isUsdtSymbol(symbol)) } }
    .distinct().sorted().also { check(it.isNotEmpty()) { "활성 USDT 현물 목록이 비어 있습니다" } }
