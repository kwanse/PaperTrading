package com.papertrading.trading

import com.papertrading.exchange.MarketCatalog
import com.papertrading.market.Book
import com.papertrading.market.Level
import com.papertrading.market.QuoteCurrency
import com.papertrading.market.LiveMarket
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

enum class Side { BUY, SELL }

internal const val QUOTE_LIFETIME_MS = 10_000L
internal val TAKER_RATE = BigDecimal("0.001")
internal val ZERO = BigDecimal.ZERO
internal fun BigDecimal.average(quantity: BigDecimal): BigDecimal = divide(quantity, 24, RoundingMode.HALF_UP)

internal fun Book.freshAt(time: Long) = time - this.time in 0..QUOTE_LIFETIME_MS

internal fun List<Level>.sweep(quantity: BigDecimal): BigDecimal? {
    var remaining = quantity
    var amount = ZERO
    for (level in this) {
        if (level.price.signum() <= 0 || level.quantity.signum() <= 0) continue
        val take = minOf(remaining, level.quantity)
        amount += level.price * take
        remaining -= take
        if (remaining.signum() == 0) return amount
    }
    return null
}

internal val WON_TRADING_RATE = BigDecimal("0.0005")

internal fun defaultMarket(asset: String) = if (asset == "USDT") QuoteCurrency.KRW else QuoteCurrency.USDT
internal fun QuoteCurrency.pairFor(asset: String) = if (this == QuoteCurrency.KRW) "KRW-$asset" else asset + "USDT"

internal val decimalInput = Regex("""[0-9]{1,18}(\.[0-9]{1,8})?""")

data class OrderTerms(
    val asset: String, val side: Side, val quantity: String? = null, val amount: String? = null,
    val market: QuoteCurrency = defaultMarket(asset), val amountCurrency: QuoteCurrency = market,
) {
    fun requested(): BigDecimal {
        require((quantity == null) != (amount == null)) { "주문 수량 또는 금액을 하나만 입력하세요." }
        require(amountCurrency == market || (amount != null && amountCurrency == QuoteCurrency.KRW)) {
            "이 거래쌍에 사용할 수 없는 주문 금액 단위입니다."
        }
        require(amount == null || side == Side.BUY) { "매도할 수량을 입력하세요." }
        val input = (amount ?: quantity).orEmpty()
        require(decimalInput.matches(input)) { "주문 값은 소수점 8자리까지 입력하세요." }
        return input.toBigDecimal().also { require(it.signum() > 0) { "주문 값은 0보다 커야 합니다." } }
    }
}

data class ExecutionQuote(
    val gross: BigDecimal, val fee: BigDecimal, val rate: BigDecimal, val quantity: BigDecimal,
    val feeAsset: String, val received: BigDecimal, val spent: BigDecimal,
    val fxBid: BigDecimal, val observedAt: Long,
) {
    fun feeUsdt(): BigDecimal = when (feeAsset) {
        "KRW" -> fee.average(fxBid)
        "USDT" -> fee
        else -> fee * gross.average(quantity)
    }
    fun view() = QuoteView(
        gross.decimalText(), gross.average(quantity).decimalText(), rate.decimalText(),
        fee.decimalText(), feeAsset, received.decimalText(), fxBid.decimalText(), observedAt,
        quantity.decimalText(), spent.decimalText(),
    )
}

data class QuoteView(
    val amount: String, val price: String, val feeRate: String, val fee: String, val feeAsset: String,
    val received: String, val usdtKrw: String, val observedAt: Long,
    val quantity: String? = null, val spent: String? = null,
)

class QuoteUnavailable(message: String) : RuntimeException(message)

data class LimitTerms(val price: BigDecimal, val amount: BigDecimal?, val reserve: BigDecimal, val fx: BigDecimal)

@Component
class TradingQuotes(private val market: LiveMarket, private val catalog: MarketCatalog, private val clock: Clock) {
    private val depths = ConcurrentHashMap<String, MatchingDepth>()

    internal fun depth(pair: String): DepthSnapshot? = depths.computeIfAbsent(pair) { MatchingDepth() }.snapshot {
        if (pair == "KRW-USDT") market.fxBook() else market.symbol(pair).book()
    }

    private fun pair(terms: OrderTerms): String {
        val won = terms.market == QuoteCurrency.KRW
        val pair = terms.market.pairFor(terms.asset)
        require(if (won) terms.asset == "USDT" || pair in catalog.wonNames else catalog.contains(pair)) {
            "지원하지 않는 거래쌍입니다."
        }
        return pair
    }

    fun prepareLimit(terms: OrderTerms, priceKrw: BigDecimal): LimitTerms {
        pair(terms)
        val fx = if (terms.market == QuoteCurrency.KRW) BigDecimal.ONE else {
            val book = market.fxBook()?.takeIf { it.freshAt(clock.millis()) }
            book?.bids?.firstOrNull()?.price?.takeIf { it.signum() > 0 }
                ?: throw QuoteUnavailable("테더 원화 환산 기준을 기다리고 있습니다.")
        }
        val rounding = if (terms.side == Side.BUY) RoundingMode.DOWN else RoundingMode.UP
        val price = priceKrw.divide(fx, 24, rounding)
        require(price.signum() > 0) { "지정가가 너무 작습니다." }
        val requested = terms.requested()
        val amount = terms.amount?.let {
            if (terms.amountCurrency == terms.market) requested else requested.divide(fx, 8, RoundingMode.DOWN)
        }
        val gross = amount ?: (requested * price).setScale(8, RoundingMode.UP)
        val reserve = if (terms.side == Side.SELL) requested else gross + when {
            terms.market == QuoteCurrency.KRW && terms.asset != "USDT" ->
                (gross * WON_TRADING_RATE).setScale(8, RoundingMode.HALF_UP)
            else -> ZERO
        }
        require(reserve.signum() > 0 && (amount == null || amount.signum() > 0)) { "주문 금액이 너무 작습니다." }
        return LimitTerms(price, amount, reserve, fx)
    }

    internal fun plan(terms: OrderTerms, limit: BigDecimal?, used: Map<BigDecimal, UsedDepth>,
                      previous: Receipt? = null): FillPlan {
        val requested = terms.requested()
        val pair = previous?.pair() ?: pair(terms)
        val fx = market.fxBook() ?: throw QuoteUnavailable("테더 원화 호가를 기다리고 있습니다.")
        val book = depth(pair) ?: throw QuoteUnavailable("종목 호가를 기다리고 있습니다.")
        val now = clock.millis()
        if (!fx.freshAt(now) || now - book.time !in 0..QUOTE_LIFETIME_MS) throw QuoteUnavailable("호가가 만료되었습니다.")
        val fxBid = fx.bids.firstOrNull()?.price?.takeIf { it.signum() > 0 }
            ?: throw QuoteUnavailable("테더 매수 호가가 없습니다.")
        val buy = terms.side == Side.BUY
        val byAmount = terms.amount != null
        val budget = if (terms.amountCurrency == terms.market) requested
            else requested.divide(fxBid, 8, RoundingMode.DOWN)
        val cumulative = FillTotals(previous)
        var left = budget
        val legs = mutableListOf<FillLeg>()
        val levels = if (buy) book.asks else book.bids
        var exhausted = false
        for ((price, depth) in levels) {
            if (limit != null && (if (buy) price > limit else price < limit)) break
            val wanted = if (byAmount) left.divide(price, 8, RoundingMode.DOWN) else left
            if (wanted.signum() == 0) { exhausted = true; break }
            val cursor = depth.cursor(used[price])
            val quantity = minOf(wanted, depth.supplied - cursor).setScale(8, RoundingMode.DOWN)
            if (quantity.signum() <= 0) continue
            val quote = cumulative.execution(terms, price, quantity, fxBid, minOf(fx.time, book.time))
            legs += FillLeg(price, quote, depth.consume(cursor, quantity))
            left -= if (byAmount) quote.gross else quantity
            if (quantity.compareTo(wanted) == 0) { exhausted = true; break }
        }
        if (legs.isEmpty()) throw QuoteUnavailable("현재 호가로 체결할 수 없습니다.")
        return FillPlan(legs, left, exhausted, book.receivedAt, levels.keys)
    }

}

private class FillTotals(previous: Receipt?) {
    private var exact = previous?.exactGross?.toBigDecimal() ?: ZERO
    private var grossTotal = previous?.quote?.amount?.toBigDecimal() ?: ZERO
    private var quantityTotal = previous?.quantity?.toBigDecimal() ?: ZERO
    private var feeTotal = previous?.quote?.fee?.toBigDecimal() ?: ZERO

    fun execution(terms: OrderTerms, price: BigDecimal, quantity: BigDecimal,
                          fxBid: BigDecimal, time: Long): ExecutionQuote {
        val buy = terms.side == Side.BUY
        val won = terms.market == QuoteCurrency.KRW
        // Round the order totals once so splitting a fill never creates an extra fee or exceeds its reservation.
        exact += price * quantity
        quantityTotal += quantity
        val roundedGross = exact.setScale(8, if (buy) RoundingMode.UP else RoundingMode.DOWN)
        val gross = roundedGross - grossTotal
        grossTotal = roundedGross
        val rate = when {
            won && terms.asset == "USDT" -> ZERO
            won -> WON_TRADING_RATE
            else -> TAKER_RATE
        }
        val baseFee = buy && !won
        val roundedFee = ((if (baseFee) quantityTotal else grossTotal) * rate).setScale(8, RoundingMode.HALF_UP)
        val fee = roundedFee - feeTotal
        feeTotal = roundedFee
        val received = (if (buy) quantity else gross) - (if (buy && won) ZERO else fee)
        val spent = if (buy) gross + (if (won) fee else ZERO) else quantity
        if (gross.signum() <= 0 || received.signum() <= 0) throw QuoteUnavailable("체결 정밀도보다 작은 주문입니다.")
        return ExecutionQuote(gross, fee, rate, quantity, if (baseFee) terms.asset else terms.market.name,
            received, spent, fxBid, time)
    }
}

internal data class FillLeg(val price: BigDecimal, val quote: ExecutionQuote, val used: UsedDepth)

internal data class FillPlan(
    val legs: List<FillLeg>, val remaining: BigDecimal, val complete: Boolean,
    val receivedAt: Long, val visiblePrices: Set<BigDecimal>,
) {
    fun aggregate(): ExecutionQuote = legs.first().quote.copy(
        gross = legs.sumOf { it.quote.gross }, fee = legs.sumOf { it.quote.fee },
        quantity = legs.sumOf { it.quote.quantity }, received = legs.sumOf { it.quote.received },
        spent = legs.sumOf { it.quote.spent },
    )
}
