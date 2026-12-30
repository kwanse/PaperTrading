package com.papertrading.trading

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
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.io.BufferedReader
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["market.enabled=false", "market.symbols=BTCUSDT", "server.shutdown=immediate"])
class OrderStreamIntegrationTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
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
    @Autowired private lateinit var rankings: InvestorRankings
    @Autowired private lateinit var jdbc: JdbcClient
    @Autowired private lateinit var transactions: TransactionTemplate
    @Autowired private lateinit var metrics: MeterRegistry

    @org.junit.jupiter.api.BeforeEach
    fun clearAccounts() {
        jdbc.sql("DELETE FROM members").update()
    }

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

    private fun next(reader: BufferedReader, portfolio: Boolean = false): Pair<String, JsonNode> {
        var id = ""
        var name = ""
        while (true) {
            val line = reader.readLine() ?: error("Order stream closed")
            if (line.startsWith("id:")) id = line.substringAfter(':').trim()
            if (line.startsWith("event:")) name = line.substringAfter(':').trim()
            if (line.startsWith("data:") && (name == "portfolio") == portfolio) return id to mapper.readTree(line.substringAfter(':'))
        }
    }

    private fun depth(size: String) {
        val book = Book(listOf(Level(99.toBigDecimal(), 10.toBigDecimal())),
            listOf(Level(100.toBigDecimal(), size.toBigDecimal())), System.currentTimeMillis())
        market.symbol("BTCUSDT").put(book)
        events.publishEvent(OrderBookChanged("BTCUSDT"))
    }

    @Test @Timeout(30)
    fun `a blocked refresh serves the previous board while price-only changes reach portfolio subscribers`() {
        val owner = member()
        depth("2")
        val buy = post(owner, "trading/orders", """{"requestId":"${UUID.randomUUID()}","asset":"BTC","side":"BUY","quantity":"1"}""")
        assertThat(buy.statusCode()).isEqualTo(202)
        connect(owner).use { stream ->
            val initial = next(stream, portfolio = true).second
            assertThat(initial["cashUsdt"].asString()).isEqualTo("9900")
            rankings.refresh()
            Executors.newSingleThreadExecutor().use { worker ->
                val refresh = transactions.execute {
                    jdbc.sql("LOCK TABLE paper_balances IN ACCESS EXCLUSIVE MODE").update()
                    val old = rankings.view("BTC", RankingBasis.TOTAL, RankingMetric.PROFIT)
                    assertThat(old.rows.single().profitUsdt).isEqualTo(initial["profitUsdt"].asString())
                    val pending = worker.submit { rankings.refresh() }
                    org.awaitility.Awaitility.await().atMost(3, TimeUnit.SECONDS).until {
                        jdbc.sql("""
                            SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE wait_event_type = 'Lock'
                                AND query LIKE '%SELECT b.*, m.nickname FROM paper_balances%')
                        """.trimIndent()).query(Boolean::class.java).single().also {
                            jdbc.sql("SELECT pg_stat_clear_snapshot()").query { _, _ -> true }.single()
                        }
                    }
                    val levels = listOf(Level(120.toBigDecimal(), 10.toBigDecimal()))
                    market.symbol("BTCUSDT").put(Book(levels, levels, System.currentTimeMillis()))
                    val newer = next(stream, portfolio = true).second
                    assertThat(newer["profitUsdt"].asString()).isEqualTo("19.76012")
                    val response = owner.send(request("trading/rankings?scope=BTC").GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                    assertThat(response.statusCode()).isEqualTo(200)
                    assertThat(mapper.readTree(response.body())["rows"][0]["profitUsdt"].asString())
                        .isEqualTo(old.rows.single().profitUsdt)
                    pending
                }!!
                refresh.get(5, TimeUnit.SECONDS)
                assertThat(rankings.view("BTC", RankingBasis.TOTAL, RankingMetric.PROFIT).rows.single().profitUsdt)
                    .isEqualTo("19.76012")
            }
        }
    }

    @Test @Timeout(60)
    fun `authenticated stream delivers committed partial fills and resumes while the order HTTP response is only an ack`() {
        val owner = member()
        val outsider = member()
        val orderId = UUID.randomUUID()
        val oldLimit = """{"requestId":"$orderId","asset":"BTC","side":"BUY","quantity":"1","limitPriceKrw":"100"}"""
        assertThat(post(owner, "trading/orders", oldLimit).statusCode()).isEqualTo(400)
        depth("1")
        val reader = connect(owner)
        val first = reader.use {
            assertThat(next(it).second.size()).isZero()
            assertThat(next(it, portfolio = true).second["cashUsdt"].asString()).isEqualTo("10000")
            val ack = post(owner, "trading/orders",
                """{"requestId":"$orderId","asset":"BTC","side":"BUY","quantity":"3","limitPriceUsdt":"100"}""")
            assertThat(ack.statusCode()).isEqualTo(202)
            assertThat(mapper.readTree(ack.body()).propertyNames()).containsExactly("requestId")
            val opened = next(it).second.required("order")
            assertThat(opened.required("status").asString()).isEqualTo("OPEN")
            val submittedAt = Instant.parse(opened.required("submittedAt").asString())
            assertThat(Instant.parse(opened.required("settledAt").asString())).isEqualTo(submittedAt)
            next(it).also { event ->
                assertThat(event.second["order"]["quantity"].asString()).isEqualTo("1")
                assertThat(event.second["order"]["status"].asString()).isEqualTo("PARTIALLY_FILLED")
            }
        }
        depth("1.5")
        connect(owner, first.first).use {
            val second = next(it)
            assertThat(second.second["order"]["quantity"].asString()).isEqualTo("1.5")
            val cancel = request("trading/orders/$orderId").DELETE().build()
            assertThat(owner.send(cancel, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200)
            val canceled = next(it).second["order"]
            assertThat(canceled["status"].asString()).isEqualTo("CANCELED")
            assertThat(canceled["canceledQuantity"].asString()).isEqualTo("1.5")
        }
        connect(outsider, first.first).use { assertThat(next(it).second.size()).isZero() }
        assertThat(metrics.get("paper.trading.book.to.commit").timer().count()).isGreaterThanOrEqualTo(2)
    }
}
