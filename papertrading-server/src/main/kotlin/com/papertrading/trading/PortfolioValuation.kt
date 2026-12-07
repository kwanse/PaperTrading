package com.papertrading.trading

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.papertrading.exchange.MarketCatalog
import com.papertrading.market.QuoteCurrency
import com.papertrading.market.Level
import com.papertrading.market.LiveMarket
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal val SEOUL = ZoneId.of("Asia/Seoul")
internal fun monthStart(time: Instant): LocalDate = time.atZone(SEOUL).toLocalDate().withDayOfMonth(1)
private val INITIAL_KRW = BigDecimal("10000000")

class ValuationBooks(private val bids: Map<String, List<Level>>) {
    fun tetherBidKrw(): String? = bids["USDT"]?.firstOrNull()?.price?.decimalText()

    private fun proceedsUsdt(balance: Balance): BigDecimal? {
        if (balance.quantity.signum() == 0 || balance.asset == "USDT") return balance.quantity
        val gross = bids[balance.asset]?.sweep(balance.quantity)?.setScale(8, RoundingMode.DOWN) ?: return null
        return gross - (gross * TAKER_RATE).setScale(8, RoundingMode.HALF_UP)
    }

    fun liquidation(balances: List<Balance>): BigDecimal? {
        var tether = ZERO
        var won = ZERO
        for (balance in balances) {
            if (balance.quantity.signum() == 0) continue
            val direct = bids["KRW-" + balance.asset]
            if (direct == null) {
                tether += proceedsUsdt(balance) ?: return null
            } else {
                val gross = direct.sweep(balance.quantity)?.setScale(8, RoundingMode.DOWN) ?: return null
                won += gross - (gross * WON_TRADING_RATE).setScale(8, RoundingMode.HALF_UP)
            }
        }
        if (tether.signum() == 0) return won
        val converted = bids["USDT"]?.sweep(tether)?.setScale(8, RoundingMode.DOWN) ?: return null
        return won + converted
    }

    fun profit(balances: List<Balance>): BigDecimal? {
        val proceeds = liquidation(balances) ?: return null
        return balances.fold(proceeds) { value, balance -> value + balance.realizedKrw - balance.costKrw }
    }
}

@Component
class ValuationFeed(
    private val market: LiveMarket, private val jdbc: JdbcClient,
    private val mapper: ObjectMapper, private val clock: Clock, private val catalog: MarketCatalog,
) {
    fun valuationMarket(asset: String) = when {
        asset == "USDT" -> QuoteCurrency.KRW
        catalog.contains(asset + "USDT") -> QuoteCurrency.USDT
        "KRW-$asset" in catalog.wonNames -> QuoteCurrency.KRW
        else -> QuoteCurrency.USDT
    }

    private fun key(asset: String) =
        if (asset != "USDT" && valuationMarket(asset) == QuoteCurrency.KRW) "KRW-$asset" else asset

    private fun pair(key: String) = if (key.startsWith("KRW-")) key else key + "USDT"
    private fun book(key: String) = if (key == "USDT") market.fxBook() else market.symbol(pair(key)).book()

    fun capture(assets: Set<String>, at: Instant): ValuationBooks {
        val bids = (assets + "USDT").map(::key).mapNotNull { asset ->
            book(asset)?.takeIf { it.freshAt(at.toEpochMilli()) }?.let { asset to it.bids }
        }.toMap()
        return ValuationBooks(bids)
    }

    @Scheduled(fixedDelay = 3000)
    fun subscribeHoldings() {
        val assets = jdbc.sql("SELECT DISTINCT asset FROM paper_balances WHERE quantity > 0 AND asset NOT IN ('KRW','USDT')")
            .query(String::class.java).list()
        val openPairs = jdbc.sql("""
            SELECT DISTINCT CASE WHEN receipt->>'market' = 'KRW' THEN 'KRW-' || asset ELSE asset || 'USDT' END
            FROM paper_open_orders JOIN paper_orders USING (member_id, request_id)
        """.trimIndent()).query(String::class.java).list()
        market.heldSymbols = (assets.map { pair(key(it)) } + openPairs).toSet()
    }

    @Scheduled(fixedDelay = 1000)
    fun saveClosingBids() {
        val now = clock.instant()
        val next = monthStart(now).plusMonths(1)
        val boundary = next.atStartOfDay(SEOUL).toInstant()
        if (boundary.toEpochMilli() - now.toEpochMilli() > QUOTE_LIFETIME_MS) return
        val assets = market.detailSymbols().map {
            if (it.startsWith("KRW-")) it.removePrefix("KRW-") else it.removeSuffix("USDT")
        }.map(::key).toSet() + "USDT"
        for (asset in assets) {
            val book = book(asset)?.takeIf { it.freshAt(boundary.toEpochMilli()) } ?: continue
            jdbc.sql("""
                INSERT INTO paper_month_end_books VALUES (?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT (month_start, asset) DO UPDATE
                SET observed_at = excluded.observed_at, bids = excluded.bids
                WHERE excluded.observed_at >= paper_month_end_books.observed_at
            """.trimIndent()).params(next, asset, book.time, mapper.writeValueAsString(book.bids)).update()
        }
    }

    fun opening(month: LocalDate): ValuationBooks {
        val bids = jdbc.sql("SELECT asset, bids FROM paper_month_end_books WHERE month_start = ?")
            .param(month).query { row, _ ->
                row.getString("asset") to mapper.readValue<List<Level>>(row.getString("bids"))
            }.list().toMap()
        return ValuationBooks(bids)
    }
}

data class PositionView(
    val balance: BalanceView, val averageCostKrw: String?, val valueKrw: String?,
    val profitKrw: String?, val returnPct: String?, val market: QuoteCurrency,
)

data class PortfolioView(
    val cashKrw: String, val totalKrw: String?, val profitKrw: String?, val returnPct: String?,
    val feesKrw: String, val feesUsdt: String, val positions: List<PositionView>, val asOf: Instant,
    val tetherBidKrw: String?, val available: Map<String, String>,
)

private fun percent(profit: BigDecimal?, cost: BigDecimal): String? =
    profit?.takeIf { cost.signum() > 0 }?.movePointRight(2)?.divide(cost, 4, RoundingMode.HALF_UP)?.decimalText()

@Service
class PaperPortfolio(
    private val accounts: PaperBalances, private val feed: ValuationFeed, private val jdbc: JdbcClient,
    private val clock: Clock,
) {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun view(member: UUID): PortfolioView {
        val balances = accounts.forMember(member)
        val reserved = accounts.reserved(member)
        val available = balances.associate { it.asset to (it.quantity - (reserved[it.asset] ?: ZERO)).decimalText() }
        val cash = balances.single { it.asset == "KRW" }.quantity
        val assets = balances.filter { it.asset != "KRW" }
        val now = clock.instant()
        val books = feed.capture(assets.map { it.asset }.toSet(), now)
        val total = books.liquidation(assets)?.plus(cash)
        val profit = total?.minus(INITIAL_KRW)
        val fees = jdbc.sql("""
            SELECT coalesce(sum((receipt->>'feeKrw')::numeric), 0), coalesce(sum((receipt->>'feeUsdt')::numeric), 0)
            FROM paper_orders WHERE member_id = ? AND filled
        """.trimIndent()).param(member).query { row, _ ->
            row.getBigDecimal(1).decimalText() to row.getBigDecimal(2).decimalText()
        }.single()
        val positions = assets.map { balance ->
            val value = books.liquidation(listOf(balance))
            val gain = value?.minus(balance.costKrw)
            val average = balance.quantity.takeIf { it.signum() > 0 }?.let { balance.costKrw.average(it) }
            PositionView(balance.view(), average?.decimalText(), value?.decimalText(), gain?.decimalText(),
                percent(gain, balance.costKrw), feed.valuationMarket(balance.asset))
        }
        return PortfolioView(cash.decimalText(), total?.decimalText(), profit?.decimalText(), percent(profit, INITIAL_KRW),
            fees.first, fees.second, positions, now, books.tetherBidKrw(), available)
    }
}
