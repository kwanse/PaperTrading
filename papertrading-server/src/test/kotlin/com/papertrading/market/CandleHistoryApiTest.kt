package com.papertrading.market

import com.fasterxml.jackson.databind.JsonNode
import com.papertrading.api.MarketQueries
import com.papertrading.storage.CandleStore
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.client.TestRestTemplate
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.nio.file.Path
import java.time.Clock

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["market.enabled=false", "market.symbols=BTCUSDT"])
@Testcontainers
@DirtiesContext
class CandleHistoryApiTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
        @TempDir @JvmStatic lateinit var directory: Path

        @DynamicPropertySource @JvmStatic fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("market.journal-path") { directory.resolve("journal").toString() }
        }
    }

    @Autowired lateinit var http: TestRestTemplate
    @Autowired lateinit var queries: MarketQueries
    @Autowired lateinit var store: CandleStore
    @Autowired lateinit var clock: Clock

    @Test fun `HTTP and websocket snapshot share the local and historical day boundary`() {
        val day = Interval.DAY.start(clock.millis())
        val price = 42.toBigDecimal()
        val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.SECOND)
        store.writeBar(key, Bar(day, price, price, price, price, price, price))
        val url = "/api/markets/BTCUSDT/candles?interval=1s&before=${day + 1}&limit=2"
        val response = http.getForObject(url, JsonNode::class.java)!!
        val candles = response["candles"]
        assertThat(candles.map { it["time"].asLong() }).containsExactly(day - 1000, day)
        assertThat(candles.map { it["close"].asInt() }).containsExactly(1, 42)
        assertThat(response["before"].asLong()).isEqualTo(day - 1000)
        assertThat(queries.snapshot(key).candles.takeLast(2).map { it.close.toInt() }).containsExactly(1, 42)
    }
}
