package com.papertrading.market

import com.papertrading.api.MarketQueries
import com.papertrading.storage.BatchWriter
import com.papertrading.storage.Journals
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import tools.jackson.databind.JsonNode
import java.nio.file.Path
import java.time.Clock

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["market.enabled=false", "market.symbols=BTCUSDT", "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unreachable"])
@AutoConfigureRestTestClient
@DirtiesContext
class CandleHistoryApiTest {
    companion object {
        @TempDir @JvmStatic lateinit var directory: Path

        @DynamicPropertySource @JvmStatic fun properties(registry: DynamicPropertyRegistry) {
            registry.add("market.candle-path") { directory.resolve("candles").toString() }
            registry.add("market.journal-path") { directory.resolve("journal").toString() }
        }
    }

    @Autowired lateinit var http: RestTestClient
    @Autowired lateinit var queries: MarketQueries
    @Autowired lateinit var writer: BatchWriter
    @Autowired lateinit var journals: Journals
    @Autowired lateinit var clock: Clock

    @Test fun `HTTP and websocket snapshot share the local and historical day boundary`() {
        val day = Interval.DAY.start(clock.millis())
        val price = 42.toBigDecimal()
        val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.SECOND)
        val bar = Bar(day, price, price, price, price, price, price)
        journals.live.append(listOf(JournalRecord(RecordKind.CANDLE, key.symbol, bar, Source.WEBSOCKET, 1)))
        writer.flush(journals.live)
        val url = "/api/markets/BTCUSDT/candles?interval=1s&before=${day + 1}&limit=2"
        val response = http.get().uri(url).exchange()
            .expectStatus().isOk()
            .expectBody(JsonNode::class.java).returnResult().responseBody!!
        val candles = response.required("candles").values()
        assertThat(candles.map { it["time"].asLong() }).containsExactly(day)
        assertThat(candles.map { it["close"].asInt() }).containsExactly(42)
        assertThat(response["before"].isNull).isTrue()
        assertThat(queries.snapshot(key).candles.map { it.close.toInt() }).containsExactly(42)
    }
}
