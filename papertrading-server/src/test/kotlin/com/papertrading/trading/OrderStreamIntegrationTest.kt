package com.papertrading.trading

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.market.Book
import com.papertrading.market.Level
import com.papertrading.market.LiveMarket
import com.papertrading.market.OrderBookChanged
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationEventPublisher
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.io.BufferedReader
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.util.UUID

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["market.enabled=false", "market.symbols=BTCUSDT", "server.shutdown=immediate"])
class OrderStreamIntegrationTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
        @JvmStatic @DynamicPropertySource fun config(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            val root = Files.createTempDirectory("paper-order-stream")
            for (path in listOf("candle", "archive", "journal")) {
                registry.add("market.$path-path") { root.resolve(path).toString() }
            }
        }
    }

    @LocalServerPort private var port = 0
    @Autowired private lateinit var mapper: ObjectMapper
    @Autowired private lateinit var market: LiveMarket
    @Autowired private lateinit var events: ApplicationEventPublisher
    @Autowired private lateinit var metrics: MeterRegistry

    private fun request(path: String) = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/$path"))
        .timeout(Duration.ofSeconds(10))

    private fun post(client: HttpClient, path: String, json: String) =
        client.send(request(path).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString())

    private fun member(): HttpClient {
        val client = HttpClient.newBuilder().cookieHandler(CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()
        val signup = post(client, "members", """{"loginId":"${UUID.randomUUID()}","password":"test password"}""")
        assertThat(signup.statusCode()).isEqualTo(201)
        return client
    }

    private fun connect(client: HttpClient, cursor: String? = null): BufferedReader {
        val req = request("trading/events").header("Accept", "text/event-stream")
        if (cursor != null) req.header("Last-Event-ID", cursor)
        val response = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream())
        assertThat(response.statusCode()).isEqualTo(200)
        return response.body().bufferedReader()
    }

    private fun next(reader: BufferedReader): Pair<String, JsonNode> {
        var id = ""
        while (true) {
            val line = reader.readLine() ?: error("Order stream closed")
            if (line.startsWith("id:")) id = line.substringAfter(':').trim()
            if (line.startsWith("data:")) return id to mapper.readTree(line.substringAfter(':'))
        }
    }

    private fun depth(size: String) {
        val book = Book(listOf(Level(99.toBigDecimal(), 10.toBigDecimal())),
            listOf(Level(100.toBigDecimal(), size.toBigDecimal())), System.currentTimeMillis())
        market.putFxBook(book)
        events.publishEvent(OrderBookChanged("KRW-USDT"))
    }

    @Test @Timeout(60)
    fun `authenticated stream delivers committed partial fills and resumes while the order HTTP response is only an ack`() {
        val owner = member()
        val outsider = member()
        val orderId = UUID.randomUUID()
        depth("1")
        val reader = connect(owner)
        val first = reader.use {
            assertThat(next(it).second.size()).isZero()
            val ack = post(owner, "trading/orders",
                """{"requestId":"$orderId","asset":"USDT","side":"BUY","quantity":"3","limitPriceKrw":"100"}""")
            assertThat(ack.statusCode()).isEqualTo(202)
            assertThat(mapper.readTree(ack.body()).fieldNames().asSequence().toList()).containsExactly("requestId")
            assertThat(next(it).second["order"]["status"].asText()).isEqualTo("OPEN")
            next(it).also { event ->
                assertThat(event.second["order"]["quantity"].asText()).isEqualTo("1")
                assertThat(event.second["order"]["status"].asText()).isEqualTo("PARTIALLY_FILLED")
            }
        }
        depth("1.5")
        connect(owner, first.first).use {
            val second = next(it)
            assertThat(second.second["order"]["quantity"].asText()).isEqualTo("1.5")
            val cancel = request("trading/orders/$orderId").DELETE().build()
            assertThat(owner.send(cancel, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200)
            val canceled = next(it).second["order"]
            assertThat(canceled["status"].asText()).isEqualTo("CANCELED")
            assertThat(canceled["canceledQuantity"].asText()).isEqualTo("1.5")
        }
        connect(outsider, first.first).use { assertThat(next(it).second.size()).isZero() }
        assertThat(metrics.get("paper.trading.book.to.commit").timer().count()).isGreaterThanOrEqualTo(2)
    }
}
