package com.papertrading.trading

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.exchange.MarketCatalog
import com.papertrading.market.Book
import com.papertrading.market.Level
import com.papertrading.market.LiveMarket
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockito.Mockito
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaperTradingTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC)
    private val market = LiveMarket()
    private lateinit var jdbc: JdbcClient
    private lateinit var balances: PaperBalances
    private lateinit var orders: PaperOrders
    private lateinit var member: UUID

    @BeforeAll fun migrate() {
        val source = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(source).load().migrate()
        jdbc = JdbcClient.create(source)
        balances = PaperBalances(jdbc)
        val catalog = Mockito.mock(MarketCatalog::class.java)
        Mockito.`when`(catalog.contains("BTCUSDT")).thenReturn(true)
        orders = PaperOrders(jdbc, balances, TradingQuotes(market, catalog, clock),
            TransactionTemplate(DataSourceTransactionManager(source)), jacksonObjectMapper().findAndRegisterModules(), clock)
    }

    @BeforeEach fun account() {
        jdbc.sql("DELETE FROM members").update()
        member = jdbc.sql("INSERT INTO members(login_id,password_hash,nickname) VALUES ('user','hash','별') RETURNING member_id")
            .query(UUID::class.java).single()
        market.putFxBook(book("1400"))
        market.symbol("BTCUSDT").put(book("100000"))
    }

    private fun book(price: String): Book {
        val levels = listOf(Level(price.toBigDecimal(), "100000".toBigDecimal()))
        return Book(levels, levels, clock.millis())
    }

    private fun order(asset: String, side: Side, quantity: String) = OrderRequest(UUID.randomUUID(), asset, side, quantity)
    private fun submit(asset: String, side: Side, quantity: String) = orders.submit(member, order(asset, side, quantity))
    private fun quantity(asset: String) = balances.forMember(member).single { it.asset == asset }.quantity

    @Test fun `two conversions cannot spend the same won`() {
        val receipts = concurrent { submit("USDT", Side.BUY, "5000") }
        assertThat(receipts.count { it.filled }).isEqualTo(1)
        assertThat(quantity("KRW")).isEqualByComparingTo("3000000")
        assertThat(quantity("USDT")).isEqualByComparingTo("5000")
    }

    @Test fun `same intent is settled once and replayed even with the feed down`() {
        val request = order("USDT", Side.BUY, "1000")
        val receipts = concurrent { orders.submit(member, request) }
        assertThat(receipts.distinct()).hasSize(1)
        market.disconnectFx()
        assertThat(orders.submit(member, request)).isEqualTo(receipts.first())
        assertThatThrownBy { orders.submit(member, request.copy(quantity = "999")) }
            .isInstanceOf(ResponseStatusException::class.java)
        assertThat(orders.history(member)).hasSize(1)
    }

    @Test fun `round trip losses equal the recorded fees and only one full sale fills`() {
        submit("USDT", Side.BUY, "1000")
        val buy = submit("BTC", Side.BUY, "0.01")
        assertThat(buy.feeUsdt).isEqualTo("1")
        assertThat(quantity("BTC")).isEqualByComparingTo("0.00999")
        val sales = concurrent { submit("BTC", Side.SELL, "0.00999") }
        assertThat(sales.single { it.filled }.feeUsdt).isEqualTo("0.999")
        assertThat(sales.single { !it.filled }.feeUsdt).isEqualTo("0")
        assertThat(quantity("USDT")).isEqualByComparingTo("998.001")
        assertThat(quantity("BTC")).isEqualByComparingTo("0")
        assertThat(balances.forMember(member).single { it.asset == "BTC" }.realizedKrw)
            .isEqualByComparingTo("-2798.6")
    }

    private fun <T> concurrent(action: () -> T): List<T> {
        val barrier = CyclicBarrier(2)
        return Executors.newFixedThreadPool(2).use { pool ->
            val tasks = List(2) { pool.submit(Callable { barrier.await(5, TimeUnit.SECONDS); action() }) }
            tasks.map { it.get(10, TimeUnit.SECONDS) }
        }
    }
}
