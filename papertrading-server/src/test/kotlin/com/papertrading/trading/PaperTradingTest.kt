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
        Mockito.`when`(catalog.wonNames).thenReturn(mapOf("KRW-BTC" to "비트코인", "KRW-WON" to "원화 종목"))
        val mapper = jacksonObjectMapper().findAndRegisterModules()
        transactions = TransactionTemplate(DataSourceTransactionManager(source))
        quotes = TradingQuotes(market, catalog, clock)
        orders = PaperOrders(jdbc, balances, quotes, transactions, OrderLedger(jdbc, mapper), clock)
        feed = ValuationFeed(market, jdbc, mapper, clock, catalog)
        portfolio = PaperPortfolio(balances, feed, jdbc, clock)
        rankings = InvestorRankings(jdbc, feed, clock, mapper)
    }

    @BeforeEach fun account() {
        clock.now = Instant.parse("2026-12-02T00:00:00Z")
        market.disconnectFx()
        jdbc.sql("TRUNCATE paper_month_end_books, paper_rankings").update()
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

    @Test fun `open limit reserves funds and fills only after the price crosses`() {
        val order = OrderRequest(UUID.randomUUID(), "USDT", Side.BUY, amount = "9000000", limitPriceKrw = "1300")
        val accepted = orders.submit(member, order)
        assertThat(accepted.status).isEqualTo(OrderStatus.OPEN)
        assertThat(orders.submit(member, order)).isEqualTo(accepted)
        assertThat(portfolio.view(member).available["KRW"]).isEqualTo("1000000")
        assertThat(orders.submit(member, order.copy(requestId = UUID.randomUUID())).status)
            .isEqualTo(OrderStatus.REJECTED)
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.result(member, order.requestId).status).isEqualTo(OrderStatus.OPEN)
        market.putFxBook(book("1300"))
        orders.queued().forEach { orders.match(it) }
        val fill = orders.result(member, order.requestId)
        assertThat(fill.status).isEqualTo(OrderStatus.FILLED)
        assertThat(fill.quote?.price?.toBigDecimal()).isEqualByComparingTo("1300")
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.submit(member, order)).isEqualTo(fill)
        assertThat(balances.reserved(member)).isEmpty()
    }

    @Test fun `immediately executable limit fills and canceled limit releases its reservation`() {
        val order = OrderRequest(UUID.randomUUID(), "USDT", Side.BUY, amount = "1400", limitPriceKrw = "1400")
        orders.submit(member, order)
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.result(member, order.requestId).status).isEqualTo(OrderStatus.FILLED)
        val sell = OrderRequest(UUID.randomUUID(), "USDT", Side.SELL, quantity = "1", limitPriceKrw = "1500")
        assertThat(orders.submit(member, sell).status).isEqualTo(OrderStatus.OPEN)
        assertThat(submit("USDT", Side.SELL, "1").status).isEqualTo(OrderStatus.REJECTED)
        assertThat(orders.cancel(member, sell.requestId).status).isEqualTo(OrderStatus.CANCELED)
        market.putFxBook(book("1500"))
        orders.queued().forEach { orders.match(it) }
        assertThat(orders.result(member, sell.requestId).status).isEqualTo(OrderStatus.CANCELED)
        assertThat(submit("USDT", Side.SELL, "1").status).isEqualTo(OrderStatus.FILLED)
    }

    @Test fun `partial executions only spend new liquidity and cancellation releases only the remainder`() {
        fun depth(size: String) {
            market.putFxBook(Book(book("99").bids,
                listOf(Level("100".toBigDecimal(), size.toBigDecimal())), clock.millis()))
        }
        depth("1")
        val request = order("USDT", Side.BUY, "3").copy(limitPriceKrw = "100")
        orders.submit(member, request)
        val queued = orders.queued().single()
        assertThat(orders.match(queued)).isTrue()
        val first = orders.result(member, request.requestId)
        assertThat(first.status).isEqualTo(OrderStatus.PARTIALLY_FILLED)
        assertThat(first.quantity).isEqualTo("1")
        assertThat(first.remainingQuantity).isEqualTo("2")
        assertThat(balances.reserved(member)["KRW"]).isEqualByComparingTo("200")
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
        assertThat(quantity("USDT")).isEqualByComparingTo("1.5")
        assertThat(quantity("KRW")).isEqualByComparingTo("9999850")
        assertThat(balances.reserved(member)).isEmpty()
        assertThat(jdbc.sql("SELECT count(*) FROM paper_fills").query(Int::class.java).single()).isEqualTo(2)
        assertThat(jdbc.sql("SELECT count(*) FROM paper_order_events").query(Int::class.java).single()).isEqualTo(4)
    }

    @Test fun `budget partial fills preserve original request and use volume weighted prices`() {
        fun ask(price: Int, size: Int) {
            market.symbol("KRW-WON").put(Book(book("99").bids,
                listOf(Level(price.toBigDecimal(), size.toBigDecimal())), clock.millis()))
        }
        val request = OrderRequest(UUID.randomUUID(), "WON", Side.BUY, amount = "190", market = QuoteCurrency.KRW,
            limitPriceKrw = "100")
        ask(100, 1)
        orders.submit(member, request)
        val queued = orders.queued().single()
        orders.match(queued)
        assertThat(orders.result(member, request.requestId).remainingAmount).isEqualTo("90")
        assertThat(portfolio.view(member).feesKrw).isEqualTo("0.05")
        ask(90, 1)
        orders.match(queued)
        val filled = orders.submit(member, request)
        assertThat(filled.status).isEqualTo(OrderStatus.FILLED)
        assertThat(filled.quantity).isEqualTo("2")
        assertThat(filled.quote?.price).isEqualTo("95")
        assertThat(filled.feeKrw).isEqualTo("0.095")
        assertThat(balances.reserved(member)).isEmpty()
    }

    @Test fun `recovery restores price then time priority before consuming a visible level`() {
        val lower = order("USDT", Side.BUY, "1").copy(limitPriceKrw = "100")
        val first = lower.copy(requestId = UUID.randomUUID(), limitPriceKrw = "101")
        val second = first.copy(requestId = UUID.randomUUID())
        listOf(lower, first, second).forEach { orders.submit(member, it) }
        val matcher = OrderMatcher(orders, quotes, market)
        try {
            matcher.restore()
            market.putFxBook(Book(book("99").bids, listOf(Level(100.toBigDecimal(), 1.toBigDecimal())), clock.millis()))
            matcher.changed(com.papertrading.market.OrderBookChanged("KRW-USDT"))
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
        val request = order("USDT", Side.BUY, "3").copy(limitPriceKrw = "100")
        orders.submit(member, request)
        market.putFxBook(Book(book("99").bids, listOf(Level(100.toBigDecimal(), 1.toBigDecimal())), clock.millis()))
        val queued = orders.queued().single()
        orders.match(queued)
        market.putFxBook(Book(book("99").bids, listOf(Level(100.toBigDecimal(), 2.toBigDecimal())), clock.millis()))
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
        assertThat(quantity("USDT")).isEqualByComparingTo(final.quantity)
        assertThat(orders.match(queued)).isFalse()
        assertThat(balances.reserved(member)).isEmpty()
    }

    @Test fun `canceling a partially filled sale keeps only executed fees and profit in the rankings`() {
        market.symbol("KRW-WON").put(book("100"))
        orders.submit(member, order("WON", Side.BUY, "3").copy(market = QuoteCurrency.KRW))
        val sell = order("WON", Side.SELL, "3").copy(market = QuoteCurrency.KRW, limitPriceKrw = "120")
        orders.submit(member, sell)
        val queued = orders.queued().single()
        for (volume in listOf("1", "1.5")) {
            market.symbol("KRW-WON").put(Book(listOf(Level(120.toBigDecimal(), volume.toBigDecimal())),
                book("121").asks, clock.millis()))
            orders.match(queued)
        }
        orders.cancel(member, sell.requestId)
        assertThat(quantity("WON")).isEqualByComparingTo("1.5")
        assertThat(portfolio.view(member).feesKrw).isEqualTo("0.24")
        val realized = rankings.view("WON", RankingPeriod.MONTH, RankingBasis.REALIZED)
        assertThat(realized.rows.single().profitKrw).isEqualTo("29.835")
    }

    @Test fun `existing receipts migrate with their original quantities and open budget reservations`() {
        val schema = "legacy_orders"
        jdbc.sql("CREATE SCHEMA legacy_orders").update()
        val join = if ('?' in postgres.jdbcUrl) "&" else "?"
        val source = DriverManagerDataSource(postgres.jdbcUrl + join + "currentSchema=$schema",
            postgres.username, postgres.password)
        val legacy = JdbcClient.create(source)
        Flyway.configure().dataSource(source).schemas(schema).target("12").load().migrate()
        val owner = legacy.sql("""
            INSERT INTO members(login_id,password_hash,nickname) VALUES ('old','hash','이전') RETURNING member_id
        """.trimIndent()).query(UUID::class.java).single()
        val mapper = jacksonObjectMapper().findAndRegisterModules()
        val filled = submit("USDT", Side.BUY, "2")
        val requested = OrderRequest(UUID.randomUUID(), "USDT", Side.BUY, amount = "1200", limitPriceKrw = "1200")
        val open = orders.submit(member, requested)
        for (receipt in listOf(filled, open)) {
            val json = mapper.valueToTree<com.fasterxml.jackson.databind.node.ObjectNode>(receipt)
            json.remove(listOf("version", "requestedQuantity", "remainingAmount", "remainingQuantity",
                "lastFillQuantity", "averagePriceKrw", "budgetRateKrw", "exactGross", "grossKrw"))
            legacy.sql("""
                INSERT INTO paper_orders VALUES (?, ?, 'USDT','BUY', ?, ?, now(), CAST(? AS jsonb))
            """.trimIndent()).params(owner, receipt.requestId, receipt.quantity.toBigDecimal(), receipt.filled, json.toString()).update()
        }
        legacy.sql("""
            INSERT INTO paper_open_orders(member_id,request_id,limit_price,quote_amount,reserved_asset,reserved_quantity)
            VALUES (?, ?, 1200, 1200, 'KRW', 1200)
        """.trimIndent()).params(owner, open.requestId).update()
        Flyway.configure().dataSource(source).schemas(schema).load().migrate()
        val migrated = OrderLedger(legacy, mapper)
        assertThat(migrated.receipt(owner, filled.requestId)?.requestedQuantity).isEqualTo("2")
        assertThat(migrated.receipt(owner, open.requestId)?.remainingAmount).isEqualTo("1200")
        assertThat(legacy.sql("SELECT quantity FROM paper_fills").query(java.math.BigDecimal::class.java).single())
            .isEqualByComparingTo("2")
    }

    @Test fun `won budget buys tether and the resulting balance immediately funds a bitcoin buy`() {
        val tether = OrderRequest(UUID.randomUUID(), "USDT", Side.BUY, amount = "140000")
        assertThat(orders.submit(member, tether).quote?.received).isEqualTo("100")
        val bitcoin = OrderRequest(UUID.randomUUID(), "BTC", Side.BUY, amount = "100")
        val filled = orders.submit(member, bitcoin)
        assertThat(filled.quantity).isEqualTo("0.001")
        assertThat(quantity("BTC")).isEqualByComparingTo("0.000999")
        assertThat(quantity("USDT")).isEqualByComparingTo("0")
        assertThat(quantity("KRW")).isEqualByComparingTo("9860000")
        assertThat(orders.submit(member, bitcoin.copy(amount = "100.00"))).isEqualTo(filled)
        assertThatThrownBy { orders.submit(member, bitcoin.copy(market = QuoteCurrency.KRW)) }
            .isInstanceOf(ResponseStatusException::class.java)
        assertThatThrownBy { orders.submit(member, bitcoin.copy(amount = null, quantity = "100")) }
            .isInstanceOf(ResponseStatusException::class.java)
    }

    @Test fun `a won-denominated bitcoin order spends tether using the fill-time FX bid`() {
        submit("USDT", Side.BUY, "100")
        val request = OrderRequest(UUID.randomUUID(), "BTC", Side.BUY, amount = "70000", amountCurrency = QuoteCurrency.KRW)
        val fill = orders.submit(member, request)
        assertThat(fill.amountCurrency).isEqualTo(QuoteCurrency.KRW)
        assertThat(fill.market).isEqualTo(QuoteCurrency.USDT)
        assertThat(fill.amount).isEqualTo("70000")
        assertThat(fill.quote?.spent).isEqualTo("50")
        assertThat(fill.quote?.received).isEqualTo("0.0004995")
        assertThat(quantity("KRW")).isEqualByComparingTo("9860000")
        assertThat(quantity("USDT")).isEqualByComparingTo("50")
        market.putFxBook(book("1500"))
        assertThat(orders.submit(member, request)).isEqualTo(fill)
        assertThatThrownBy { orders.submit(member, request.copy(amountCurrency = QuoteCurrency.USDT)) }
            .isInstanceOf(ResponseStatusException::class.java)
        val second = orders.submit(member, request.copy(requestId = UUID.randomUUID(), amount = "75000"))
        assertThat(second.quote?.spent).isEqualTo("50")
        assertThat(quantity("USDT")).isEqualByComparingTo("0")
    }

    @Test fun `won-only market fills across levels and values the holding on its won bids`() {
        val levels = listOf(Level(100.toBigDecimal(), 1.toBigDecimal()), Level(200.toBigDecimal(), 2.toBigDecimal()))
        market.symbol("KRW-WON").put(Book(book("100").bids, levels, clock.millis()))
        val buy = OrderRequest(UUID.randomUUID(), "WON", Side.BUY, amount = "350", market = QuoteCurrency.KRW)
        val receipt = orders.submit(member, buy)
        assertThat(receipt.quantity).isEqualTo("2.25")
        assertThat(receipt.feeKrw).isEqualTo("0.175")
        assertThat(receipt.quote?.feeAsset).isEqualTo("KRW")
        assertThat(quantity("KRW")).isEqualByComparingTo("9999649.825")
        feed.subscribeHoldings()
        assertThat(market.heldSymbols).contains("KRW-WON")
        assertThat(portfolio.view(member).positions.single().valueKrw).isEqualTo("224.8875")
        val sale = orders.submit(member, order("WON", Side.SELL, "2.25").copy(market = QuoteCurrency.KRW))
        assertThat(sale.quote?.received).isEqualTo("224.8875")
        assertThat(quantity("KRW")).isEqualByComparingTo("9999874.7125")
        assertThat(portfolio.view(member).feesKrw).isEqualTo("0.2875")
    }

    @Test fun `budget rounds down base units and a failed budget order can be replayed`() {
        market.putFxBook(book("3"))
        val request = OrderRequest(UUID.randomUUID(), "USDT", Side.BUY, amount = "10")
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

    @Test fun `rankings value carryover holdings at Seoul month start and preserve realized profit`() {
        clock.now = Instant.parse("2026-11-30T14:59:55Z")
        market.disconnectFx()
        market.putFxBook(book("1400"))
        market.symbol("BTCUSDT").put(book("100000"))
        submit("USDT", Side.BUY, "1000")
        submit("BTC", Side.BUY, "0.01")
        feed.subscribeHoldings()
        clock.now = Instant.parse("2026-11-30T14:59:59Z")
        market.symbol("BTCUSDT").put(book("110000"))
        feed.saveClosingBids()

        clock.now = Instant.parse("2026-12-01T00:00:00Z")
        market.putFxBook(book("1400"))
        market.symbol("BTCUSDT").put(book("120000"))
        assertThat(portfolio.view(member).profitKrw).isEqualTo("276641.68")
        submit("BTC", Side.SELL, "0.00999")
        rankings.refresh()
        assertThat(rankings.view("BTC", RankingPeriod.MONTH, RankingBasis.REALIZED).rows.single().profitKrw)
            .isEqualTo("276641.68")
        assertThat(rankings.view("*", RankingPeriod.MONTH, RankingBasis.TOTAL).rows.single().profitKrw)
            .isEqualTo("139720.14")
        assertThat(portfolio.view(member).feesKrw).isEqualTo("3078.32")
        clock.now = clock.instant().plusSeconds(60)
        rankings.refresh()
        assertThat(rankings.view("*", RankingPeriod.MONTH, RankingBasis.TOTAL).stale).isTrue()
    }

    @Test fun `a quote expiring while waiting for the account lock cannot debit the account`() {
        Executors.newSingleThreadExecutor().use { pool ->
            val waiting = transactions.execute {
                jdbc.sql("SELECT member_id FROM paper_balances WHERE member_id = ? FOR UPDATE")
                    .param(member).query(UUID::class.java).single()
                val order = pool.submit(Callable { submit("USDT", Side.BUY, "10") })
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
            assertThat(quantity("KRW")).isEqualByComparingTo("10000000")
        }
    }

    @Test fun `partial sale and holding tether assign FX profit to tether only once`() {
        submit("USDT", Side.BUY, "1000")
        submit("BTC", Side.BUY, "0.005")
        market.putFxBook(book("1500"))
        submit("BTC", Side.SELL, "0.002")
        val account = portfolio.view(member)
        val bitcoin = account.positions.single { it.balance.asset == "BTC" }
        val tether = account.positions.single { it.balance.asset == "USDT" }
        assertThat(bitcoin.balance.quantity).isEqualTo("0.002995")
        assertThat(account.profitKrw!!.toBigDecimal()).isEqualByComparingTo(
            bitcoin.profitKrw!!.toBigDecimal() + bitcoin.balance.realizedKrw.toBigDecimal()
                + tether.profitKrw!!.toBigDecimal() + tether.balance.realizedKrw.toBigDecimal()
        )
        rankings.refresh()
        assertThat(rankings.view("BTC", RankingPeriod.LIFETIME, RankingBasis.REALIZED).rows.single().profitKrw)
            .isEqualTo(bitcoin.balance.realizedKrw)
    }

    @Test fun `rollback does not leave a fee, receipt or debit behind`() {
        transactions.executeWithoutResult {
            submit("USDT", Side.BUY, "1000")
            submit("BTC", Side.BUY, "0.01")
            it.setRollbackOnly()
        }
        assertThat(quantity("KRW")).isEqualByComparingTo("10000000")
        assertThat(orders.history(member)).isEmpty()
        assertThat(portfolio.view(member).feesKrw).isEqualTo("0")
    }

    private fun <T> concurrent(action: () -> T): List<T> {
        val barrier = CyclicBarrier(2)
        return Executors.newFixedThreadPool(2).use { pool ->
            val tasks = List(2) { pool.submit(Callable { barrier.await(5, TimeUnit.SECONDS); action() }) }
            tasks.map { it.get(10, TimeUnit.SECONDS) }
        }
    }
}
