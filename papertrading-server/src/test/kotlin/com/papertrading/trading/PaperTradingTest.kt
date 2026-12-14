package com.papertrading.trading

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.exchange.MarketCatalog
import com.papertrading.market.Book
import com.papertrading.market.Level
import com.papertrading.market.QuoteCurrency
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

    private val clock = object : Clock() {
        @Volatile var now: Instant = Instant.EPOCH
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = Clock.fixed(now, zone)
        override fun instant() = now
    }
    private lateinit var quotes: TradingQuotes
    private lateinit var feed: ValuationFeed
    private lateinit var portfolio: PaperPortfolio
    private lateinit var rankings: InvestorRankings
    private lateinit var transactions: TransactionTemplate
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
        Mockito.`when`(catalog.symbols).thenReturn(listOf("BTCUSDT"))
        val mapper = jacksonObjectMapper().findAndRegisterModules()
        transactions = TransactionTemplate(DataSourceTransactionManager(source))
        quotes = TradingQuotes(market, catalog, clock)
        orders = PaperOrders(jdbc, balances, quotes, transactions, OrderLedger(jdbc, mapper), clock)
        feed = ValuationFeed(market)
        portfolio = PaperPortfolio(balances, feed, clock)
        rankings = InvestorRankings(jdbc, feed, clock, catalog)
    }

    @BeforeEach fun account() {
        clock.now = Instant.parse("2026-12-02T00:00:00Z")
        market.symbol("BTCUSDT").clearDetail()
        jdbc.sql("TRUNCATE paper_month_end_books, paper_rankings").update()
        jdbc.sql("DELETE FROM members").update()
        member = jdbc.sql("INSERT INTO members(login_id,password_hash,nickname) VALUES ('user','hash','별') RETURNING member_id")
            .query(UUID::class.java).single()
        market.symbol("BTCUSDT").put(book("100000"))
    }

    private fun book(price: String): Book {
        val levels = listOf(Level(price.toBigDecimal(), "100000".toBigDecimal()))
        return Book(levels, levels, clock.millis())
    }

    private fun order(asset: String, side: Side, quantity: String) = OrderRequest(UUID.randomUUID(), asset, side, quantity)
    private fun submit(asset: String, side: Side, quantity: String) = orders.submit(member, order(asset, side, quantity))
    private fun quantity(asset: String) = balances.forMember(member).single { it.asset == asset }.quantity

    @Test fun `open limit reserves funds and fills only after the price crosses`() {
        val order = OrderRequest(UUID.randomUUID(), "BTC", Side.BUY, amount = "9100", limitPriceUsdt = "1300")
        val accepted = orders.submit(member, order)
        assertThat(accepted.status).isEqualTo(OrderStatus.OPEN)
        assertThat(orders.submit(member, order)).isEqualTo(accepted)
        assertThat(portfolio.view(member).available["USDT"]).isEqualTo("900")
        assertThat(orders.submit(member, order.copy(requestId = UUID.randomUUID())).status)
            .isEqualTo(OrderStatus.REJECTED)
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.result(member, order.requestId).status).isEqualTo(OrderStatus.OPEN)
        market.symbol("BTCUSDT").put(book("1300"))
        orders.queued().forEach { orders.match(it) }
        val fill = orders.result(member, order.requestId)
        assertThat(fill.status).isEqualTo(OrderStatus.FILLED)
        assertThat(fill.quote?.price?.toBigDecimal()).isEqualByComparingTo("1300")
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.submit(member, order)).isEqualTo(fill)
        assertThat(balances.reserved(member)).isEmpty()
    }

    @Test fun `immediately executable limit fills and canceled limit releases its reservation`() {
        market.symbol("BTCUSDT").put(book("1400"))
        val order = OrderRequest(UUID.randomUUID(), "BTC", Side.BUY, amount = "1400", limitPriceUsdt = "1400")
        orders.submit(member, order)
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.result(member, order.requestId).status).isEqualTo(OrderStatus.FILLED)
        val sell = OrderRequest(UUID.randomUUID(), "BTC", Side.SELL, quantity = "0.999", limitPriceUsdt = "1500")
        assertThat(orders.submit(member, sell).status).isEqualTo(OrderStatus.OPEN)
        assertThat(submit("BTC", Side.SELL, "0.999").status).isEqualTo(OrderStatus.REJECTED)
        assertThat(orders.cancel(member, sell.requestId).status).isEqualTo(OrderStatus.CANCELED)
        market.symbol("BTCUSDT").put(book("1500"))
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.result(member, sell.requestId).status).isEqualTo(OrderStatus.CANCELED)
        assertThat(submit("BTC", Side.SELL, "0.999").status).isEqualTo(OrderStatus.FILLED)
    }

    @Test fun `partial executions only spend new liquidity and cancellation releases only the remainder`() {
        fun depth(size: String) {
            market.symbol("BTCUSDT").put(Book(book("99").bids,
                listOf(Level("100".toBigDecimal(), size.toBigDecimal())), clock.millis()))
        }
        depth("1")
        val request = order("BTC", Side.BUY, "3").copy(limitPriceUsdt = "100")
        orders.submit(member, request)
        val queued = orders.queued().single()
        assertThat(orders.match(queued)).isTrue()
        val first = orders.result(member, request.requestId)
        assertThat(first.status).isEqualTo(OrderStatus.PARTIALLY_FILLED)
        assertThat(first.quantity).isEqualTo("1")
        assertThat(first.remainingQuantity).isEqualTo("2")
        assertThat(balances.reserved(member)["USDT"]).isEqualByComparingTo("200")
        assertThatThrownBy { orders.preview(member, request.terms()) }.isInstanceOf(QuoteUnavailable::class.java)
        depth("1.0")
        orders.match(queued)
        assertThat(orders.submit(member, request)).isEqualTo(first)
        depth("1.5")
        assertThat(orders.preview(member, request.terms()).quantity).isEqualTo("0.5")
        orders.match(queued)
        val canceled = orders.cancel(member, request.requestId)
        assertThat(canceled.quantity).isEqualTo("1.5")
        assertThat(canceled.remainingQuantity).isEqualTo("0")
        assertThat(canceled.canceledQuantity).isEqualTo("1.5")
        assertThat(canceled.version).isEqualTo(4)
        assertThat(orders.match(queued)).isFalse()
        assertThat(quantity("BTC")).isEqualByComparingTo("1.4985")
        assertThat(quantity("USDT")).isEqualByComparingTo("9850")
        assertThat(balances.reserved(member)).isEmpty()
        assertThat(jdbc.sql("SELECT count(*) FROM paper_fills").query(Int::class.java).single()).isEqualTo(2)
        assertThat(jdbc.sql("SELECT count(*) FROM paper_order_events").query(Int::class.java).single()).isEqualTo(4)
    }

    @Test fun `budget partial fills preserve original request and use volume weighted prices`() {
        fun ask(price: Int, size: Int) {
            market.symbol("BTCUSDT").put(Book(book("99").bids,
                listOf(Level(price.toBigDecimal(), size.toBigDecimal())), clock.millis()))
        }
        val request = OrderRequest(UUID.randomUUID(), "BTC", Side.BUY, amount = "190",
            limitPriceUsdt = "100")
        ask(100, 1)
        orders.submit(member, request)
        val queued = orders.queued().single()
        orders.match(queued)
        assertThat(orders.result(member, request.requestId).remainingAmount).isEqualTo("90")
        assertThat(portfolio.view(member).feesUsdt).isEqualTo("0.1")
        ask(90, 1)
        orders.match(queued)
        val filled = orders.submit(member, request)
        assertThat(filled.status).isEqualTo(OrderStatus.FILLED)
        assertThat(filled.quantity).isEqualTo("2")
        assertThat(filled.quote?.price).isEqualTo("95")
        assertThat(filled.feeUsdt).isEqualTo("0.19")
        assertThat(balances.reserved(member)).isEmpty()
    }

    @Test fun `recovery restores price then time priority before consuming a visible level`() {
        val lower = order("BTC", Side.BUY, "1").copy(limitPriceUsdt = "100")
        val first = lower.copy(requestId = UUID.randomUUID(), limitPriceUsdt = "101")
        val second = first.copy(requestId = UUID.randomUUID())
        listOf(lower, first, second).forEach { orders.submit(member, it) }
        val matcher = OrderMatcher(orders, quotes, market)
        try {
            matcher.restore()
            market.symbol("BTCUSDT").put(Book(book("99").bids, listOf(Level(100.toBigDecimal(), 1.toBigDecimal())), clock.millis()))
            matcher.changed(com.papertrading.market.OrderBookChanged("BTCUSDT"))
            org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted {
                assertThat(orders.result(member, first.requestId).status).isEqualTo(OrderStatus.FILLED)
            }
            assertThat(orders.result(member, lower.requestId).status).isEqualTo(OrderStatus.OPEN)
            assertThat(orders.result(member, second.requestId).status).isEqualTo(OrderStatus.OPEN)
        } finally {
            matcher.stop()
        }
    }

    @Test fun `a partial fill racing cancellation cannot debit the canceled remainder`() {
        val request = order("BTC", Side.BUY, "3").copy(limitPriceUsdt = "100")
        orders.submit(member, request)
        market.symbol("BTCUSDT").put(Book(book("99").bids, listOf(Level(100.toBigDecimal(), 1.toBigDecimal())), clock.millis()))
        val queued = orders.queued().single()
        orders.match(queued)
        market.symbol("BTCUSDT").put(Book(book("99").bids, listOf(Level(100.toBigDecimal(), 2.toBigDecimal())), clock.millis()))
        val race = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val match = pool.submit { race.await(); orders.match(queued) }
            val cancel = pool.submit { race.await(); orders.cancel(member, request.requestId) }
            match.get(5, TimeUnit.SECONDS)
            cancel.get(5, TimeUnit.SECONDS)
        }
        val final = orders.result(member, request.requestId)
        assertThat(final.status).isEqualTo(OrderStatus.CANCELED)
        assertThat(final.quantity).isIn("1", "2")
        assertThat(final.quantity.toBigDecimal() + final.canceledQuantity!!.toBigDecimal()).isEqualByComparingTo("3")
        assertThat(quantity("BTC")).isEqualByComparingTo(final.quantity.toBigDecimal() * "0.999".toBigDecimal())
        assertThat(orders.match(queued)).isFalse()
        assertThat(balances.reserved(member)).isEmpty()
    }

    @Test fun `migration starts existing members with a clean USDT ledger`() {
        val schema = "legacy_orders"
        jdbc.sql("CREATE SCHEMA legacy_orders").update()
        val join = if ('?' in postgres.jdbcUrl) "&" else "?"
        val source = DriverManagerDataSource(postgres.jdbcUrl + join + "currentSchema=$schema",
            postgres.username, postgres.password)
        val legacy = JdbcClient.create(source)
        Flyway.configure().dataSource(source).schemas(schema).target("13").load().migrate()
        val owner = legacy.sql("""
            INSERT INTO members(login_id,password_hash,nickname) VALUES ('old','hash','이전') RETURNING member_id
        """.trimIndent()).query(UUID::class.java).single()
        val id = UUID.randomUUID()
        legacy.sql("INSERT INTO paper_orders VALUES (?, ?, 'USDT','BUY', 0, false, now(), '{}'::jsonb)")
            .params(owner, id).update()
        legacy.sql("""
            INSERT INTO paper_open_orders(member_id,request_id,limit_price,quote_amount,reserved_asset,reserved_quantity)
            VALUES (?, ?, 1200, 1200, 'KRW', 1200)
        """.trimIndent()).params(owner, id).update()
        Flyway.configure().dataSource(source).schemas(schema).load().migrate()
        assertThat(PaperBalances(legacy).forMember(owner).single().asset).isEqualTo("USDT")
        assertThat(PaperBalances(legacy).forMember(owner).single().quantity).isEqualByComparingTo("10000")
        assertThat(PaperBalances(legacy).reserved(owner)).isEmpty()
        assertThat(legacy.sql("SELECT count(*) FROM paper_orders").query(Int::class.java).single()).isZero()
    }

    @Test fun `won orders and won budgets are rejected`() {
        val buy = order("BTC", Side.BUY, "1")
        assertThatThrownBy { orders.submit(member, buy.copy(market = QuoteCurrency.KRW)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { orders.submit(member, buy.copy(quantity = null, amount = "10", amountCurrency = QuoteCurrency.KRW)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `budget rounds down base units and a failed budget order can be replayed`() {
        market.symbol("BTCUSDT").put(book("3"))
        val request = OrderRequest(UUID.randomUUID(), "BTC", Side.BUY, amount = "10")
        val fill = orders.submit(member, request)
        assertThat(fill.quantity).isEqualTo("3.33333333")
        assertThat(fill.quote?.spent).isEqualTo("9.99999999")
        val excessive = request.copy(requestId = UUID.randomUUID(), amount = "10000000")
        val rejected = orders.submit(member, excessive)
        assertThat(rejected.filled).isFalse()
        assertThat(rejected.quantity).isEqualTo("0")
        assertThat(rejected.amount).isEqualTo("10000000")
        assertThat(orders.submit(member, excessive)).isEqualTo(rejected)
    }

    @Test fun `two purchases cannot spend the same tether`() {
        val receipts = concurrent { submit("BTC", Side.BUY, "0.07") }
        assertThat(receipts.count { it.filled }).isEqualTo(1)
        assertThat(quantity("USDT")).isEqualByComparingTo("3000")
        assertThat(quantity("BTC")).isEqualByComparingTo("0.06993")
    }

    @Test fun `same intent is settled once and replayed even with the feed down`() {
        val request = order("BTC", Side.BUY, "0.01")
        val receipts = concurrent { orders.submit(member, request) }
        assertThat(receipts.distinct()).hasSize(1)
        market.symbol("BTCUSDT").clearDetail()
        assertThat(orders.submit(member, request)).isEqualTo(receipts.first())
        assertThatThrownBy { orders.submit(member, request.copy(quantity = "999")) }
            .isInstanceOf(ResponseStatusException::class.java)
        assertThat(orders.history(member)).hasSize(1)
    }

    @Test fun `round trip losses equal the recorded fees and only one full sale fills`() {
        val buy = submit("BTC", Side.BUY, "0.01")
        assertThat(buy.feeUsdt).isEqualTo("1")
        assertThat(quantity("BTC")).isEqualByComparingTo("0.00999")
        val sales = concurrent { submit("BTC", Side.SELL, "0.00999") }
        assertThat(sales.single { it.filled }.feeUsdt).isEqualTo("0.999")
        assertThat(sales.single { !it.filled }.feeUsdt).isEqualTo("0")
        assertThat(quantity("USDT")).isEqualByComparingTo("9998.001")
        assertThat(quantity("BTC")).isEqualByComparingTo("0")
        assertThat(balances.forMember(member).single { it.asset == "BTC" }.realizedUsdt)
            .isEqualByComparingTo("-1.999")
    }

    @Test fun `quotes revalue lifetime performance while payouts leave returns unchanged`() {
        val buy = submit("BTC", Side.BUY, "0.01")
        assertThat(buy.filled).isTrue()
        rankings.refresh()
        val before = rankings.view("*", RankingBasis.TOTAL, RankingMetric.RETURN)
        market.symbol("BTCUSDT").put(book("120000"))
        clock.now = clock.now.plusSeconds(1)
        assertThat(rankings.view("*", RankingBasis.TOTAL, RankingMetric.RETURN)).isEqualTo(before)
        rankings.refresh()
        val account = portfolio.view(member)
        assertThat(account.profitUsdt).isEqualTo("197.6012")
        assertThat(rankings.view("BTC", RankingBasis.TOTAL, RankingMetric.RETURN).rows.single().returnPct)
            .isEqualTo("19.76012")
        val grants = PaperGrants(jdbc, balances, portfolio)
        val payment = UsdtGrant(UUID.randomUUID(), 1000.toBigDecimal())
        repeat(2) { transactions.executeWithoutResult { grants.credit(member, payment) } }
        assertThat(portfolio.view(member).cashUsdt).isEqualTo("10000")
        rankings.refresh()
        val funded = rankings.view("*", RankingBasis.TOTAL, RankingMetric.RETURN).rows.single()
        assertThat(funded.profitUsdt).isEqualTo(account.profitUsdt)
        assertThat(funded.returnPct!!.toBigDecimal().setScale(8, java.math.RoundingMode.HALF_UP))
            .isEqualByComparingTo(account.returnPct)
        clock.now = clock.now.plusSeconds(11)
        rankings.refresh()
        assertThat(rankings.view("*", RankingBasis.TOTAL, RankingMetric.RETURN).stale).isTrue()
        assertThat(rankings.view("*", RankingBasis.REALIZED, RankingMetric.PROFIT).stale).isFalse()
    }

    @Test fun `realized amount and rate order closed positions independently with shared ranks`() {
        fun closedPosition(owner: UUID, cost: Int, profit: Int) {
            jdbc.sql("""
                INSERT INTO paper_balances(member_id, asset, quantity, cost_usdt, realized_usdt, sold_cost_usdt)
                VALUES (?, 'BTC', 0, 0, ?, ?)
            """.trimIndent()).params(owner, profit, cost).update()
            jdbc.sql("UPDATE paper_balances SET quantity = quantity + ? WHERE member_id = ? AND asset = 'USDT'")
                .params(profit, owner).update()
        }
        closedPosition(member, 1000, 100)
        for (name in listOf("second", "third")) {
            val owner = jdbc.sql("""
                INSERT INTO members(login_id, nickname, password_hash) VALUES (?, ?, 'hash') RETURNING member_id
            """.trimIndent()).params(name, name).query(UUID::class.java).single()
            closedPosition(owner, 100, 20)
        }
        rankings.refresh()
        for (basis in RankingBasis.entries) {
            val amounts = rankings.view("BTC", basis, RankingMetric.PROFIT).rows
            assertThat(amounts.map { it.rank }).containsExactly(1, 2, 2)
            assertThat(amounts.first().nickname).isEqualTo("별")
            val rates = rankings.view("BTC", basis, RankingMetric.RETURN).rows
            assertThat(rates.map { it.rank }).containsExactly(1, 1, 3)
            assertThat(rates.last().nickname).isEqualTo("별")
        }
        assertThat(rankings.view("*", RankingBasis.REALIZED, RankingMetric.RETURN).rows.last().returnPct)
            .isEqualTo("10")
        assertThat(rankings.view("*", RankingBasis.TOTAL, RankingMetric.RETURN).rows.first().returnPct)
            .isEqualTo("1")
    }

    @Test fun `a quote expiring while waiting for the account lock cannot debit the account`() {
        Executors.newSingleThreadExecutor().use { pool ->
            val waiting = transactions.execute {
                jdbc.sql("SELECT member_id FROM paper_balances WHERE member_id = ? FOR UPDATE")
                    .param(member).query(UUID::class.java).single()
                val order = pool.submit(Callable { submit("BTC", Side.BUY, "10") })
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                    WHERE wait_event_type = 'Lock' AND query LIKE '%paper_balances%FOR UPDATE%')
                """.trimIndent()).query(Boolean::class.java).single()) {
                    check(System.nanoTime() < deadline) { "주문이 계좌 잠금에 도달하지 않았습니다." }
                    // PostgreSQL pins statistics for a transaction until its snapshot is cleared.
                    jdbc.sql("SELECT pg_stat_clear_snapshot()").query { _, _ -> true }.single()
                    Thread.sleep(10)
                }
                clock.now = clock.instant().plusSeconds(11)
                order
            }!!
            assertThat(waiting.get(5, TimeUnit.SECONDS).message).contains("만료")
            assertThat(quantity("USDT")).isEqualByComparingTo("10000")
        }
    }

    @Test fun `a partial sale keeps both the realized and the remaining cost basis`() {
        submit("BTC", Side.BUY, "0.005")
        submit("BTC", Side.SELL, "0.002")
        val account = portfolio.view(member)
        val bitcoin = account.positions.single()
        assertThat(bitcoin.balance.quantity).isEqualTo("0.002995")
        assertThat(account.profitUsdt!!.toBigDecimal()).isEqualByComparingTo(
            bitcoin.profitUsdt!!.toBigDecimal() + bitcoin.balance.realizedUsdt.toBigDecimal())
        rankings.refresh()
        val score = rankings.view("BTC", RankingBasis.REALIZED, RankingMetric.RETURN).rows.single()
        assertThat(score.profitUsdt).isEqualTo(bitcoin.balance.realizedUsdt)
        assertThat(score.returnPct!!.toBigDecimal()).isCloseTo("-0.1999".toBigDecimal(),
            org.assertj.core.data.Offset.offset("0.00000001".toBigDecimal()))
    }

    @Test fun `rollback does not leave a fee, receipt or debit behind`() {
        transactions.executeWithoutResult {
            submit("BTC", Side.BUY, "0.01")
            it.setRollbackOnly()
        }
        assertThat(quantity("USDT")).isEqualByComparingTo("10000")
        assertThat(orders.history(member)).isEmpty()
        assertThat(portfolio.view(member).feesUsdt).isEqualTo("0")
    }

    private fun <T> concurrent(action: () -> T): List<T> {
        val barrier = CyclicBarrier(2)
        return Executors.newFixedThreadPool(2).use { pool ->
            val tasks = List(2) { pool.submit(Callable { barrier.await(5, TimeUnit.SECONDS); action() }) }
            tasks.map { it.get(10, TimeUnit.SECONDS) }
        }
    }
}
