package com.papertrading.trading

import com.papertrading.market.Level
import com.papertrading.market.LiveMarket
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Instant
import java.util.UUID

internal fun percent(profit: BigDecimal?, capital: BigDecimal): BigDecimal? =
    profit?.takeIf { capital.signum() > 0 }?.movePointRight(2)?.divide(capital, 16, RoundingMode.HALF_UP)

class ValuationBooks(private val bids: Map<String, List<Level>>) {
    fun value(balance: Balance): BigDecimal? {
        if (balance.quantity.signum() == 0 || balance.asset == "USDT") return balance.quantity
        val gross = bids[balance.asset]?.sweep(balance.quantity)?.setScale(8, RoundingMode.DOWN) ?: return null
        return gross - (gross * TAKER_RATE).setScale(8, RoundingMode.HALF_UP)
    }
}

@Component
class ValuationFeed(private val market: LiveMarket) {
    fun capture(assets: Set<String>, at: Instant): ValuationBooks {
        val bids = assets.mapNotNull { asset ->
            val book = market.symbol(asset + "USDT").book()?.takeIf { it.freshAt(at.toEpochMilli()) }
            book?.let { asset to it.bids }
        }.toMap()
        return ValuationBooks(bids)
    }

    fun subscribe(assets: Set<String>) {
        market.heldSymbols = assets.map { it + "USDT" }.toSet()
    }
}

data class PositionView(
    val balance: BalanceView, val averageCostUsdt: String?, val valueUsdt: String?,
    val profitUsdt: String?, val returnPct: String?,
)

data class PortfolioView(
    val cashUsdt: String, val totalUsdt: String?, val profitUsdt: String?, val returnPct: String?,
    val feesUsdt: String, val positions: List<PositionView>, val available: Map<String, String>, val asOf: Instant,
)

data class AccountHoldings(val balances: List<Balance>, val reserved: Map<String, BigDecimal>) {
    val assets = balances.filter { it.asset != "USDT" && it.quantity.signum() > 0 }.map { it.asset }.toSet()

    fun value(books: ValuationBooks, now: Instant): PortfolioView {
        val cash = balances.single { it.asset == "USDT" }
        val available = balances.associate { it.asset to (it.quantity - (reserved[it.asset] ?: ZERO)).decimalText() }
        var equity: BigDecimal? = cash.quantity
        val positions = balances.filter { it.asset != "USDT" }.map { balance ->
            val value = books.value(balance)
            equity = value?.let { equity?.plus(it) }
            val profit = value?.minus(balance.costUsdt)
            val average = balance.quantity.takeIf { it.signum() > 0 }?.let { balance.costUsdt.average(it) }
            PositionView(balance.view(), average?.decimalText(), value?.decimalText(), profit?.decimalText(),
                percent(profit, balance.costUsdt)?.decimalText())
        }
        return PortfolioView(cash.quantity.decimalText(), equity?.decimalText(), equity?.minus(cash.costUsdt)?.decimalText(),
            percent(equity?.minus(cash.fundUnits), cash.fundUnits)?.decimalText(), cash.feesUsdt.decimalText(),
            positions, available, now)
    }
}

@Service
class PaperPortfolio(private val accounts: PaperBalances, private val feed: ValuationFeed, private val clock: Clock) {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun holdings(member: UUID) = AccountHoldings(accounts.forMember(member), accounts.reserved(member))

    fun evaluate(holdings: AccountHoldings): PortfolioView {
        val now = clock.instant()
        return holdings.value(feed.capture(holdings.assets, now), now)
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun view(member: UUID): PortfolioView = evaluate(holdings(member))
}
