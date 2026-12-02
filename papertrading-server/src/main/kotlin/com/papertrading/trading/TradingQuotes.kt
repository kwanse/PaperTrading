package com.papertrading.trading

import com.papertrading.exchange.MarketCatalog
import com.papertrading.market.Book
import com.papertrading.market.Level
import com.papertrading.market.LiveMarket
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock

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

data class OrderTerms(val asset: String, val side: Side, val quantity: String) {
    fun units(): BigDecimal {
        require(Regex("""[0-9]{1,18}(\.[0-9]{1,8})?""").matches(quantity)) { "수량은 소수점 8자리까지 입력하세요." }
        return quantity.toBigDecimal().also { require(it.signum() > 0) { "수량은 0보다 커야 합니다." } }
    }
}

data class ExecutionQuote(
    val gross: BigDecimal, val fee: BigDecimal, val rate: BigDecimal,
    val feeAsset: String, val received: BigDecimal, val fxBid: BigDecimal, val observedAt: Long,
) {
    fun feeUsdt(terms: OrderTerms) = if (feeAsset == "USDT") fee else fee * gross.average(terms.units())
    fun view(terms: OrderTerms) = QuoteView(
        gross.decimalText(), gross.average(terms.units()).decimalText(), rate.decimalText(),
        fee.decimalText(), feeAsset, received.decimalText(), fxBid.decimalText(), observedAt,
    )
}

data class QuoteView(
    val amount: String, val price: String, val feeRate: String, val fee: String, val feeAsset: String,
    val received: String, val usdtKrw: String, val observedAt: Long,
)

class QuoteUnavailable(message: String) : RuntimeException(message)

@Component
class TradingQuotes(private val market: LiveMarket, private val catalog: MarketCatalog, private val clock: Clock) {
    fun capture(terms: OrderTerms): ExecutionQuote {
        val conversion = terms.asset == "USDT"
        require(conversion || catalog.contains(terms.asset + "USDT")) { "지원하지 않는 거래 종목입니다." }
        val quantity = terms.units()
        val fx = market.fxBook() ?: throw QuoteUnavailable("테더 원화 호가를 기다리고 있습니다.")
        val book = if (conversion) fx else market.symbol(terms.asset + "USDT").book()
            ?: throw QuoteUnavailable("종목 호가를 기다리고 있습니다.")
        val now = clock.millis()
        if (!fx.freshAt(now) || !book.freshAt(now)) throw QuoteUnavailable("호가가 만료되었습니다.")
        val buy = terms.side == Side.BUY
        val levels = if (buy) book.asks else book.bids
        val gross = levels.sweep(quantity)?.setScale(8, if (buy) RoundingMode.UP else RoundingMode.DOWN)
            ?: throw QuoteUnavailable("현재 호가 수량으로 전량 체결할 수 없습니다.")
        val quoteAsset = if (conversion) "KRW" else "USDT"
        val received = if (buy) quantity else gross
        val rate = if (conversion) ZERO else TAKER_RATE
        val fee = (received * rate).setScale(8, RoundingMode.HALF_UP)
        if (gross.signum() <= 0 || received <= fee) throw QuoteUnavailable("체결 정밀도보다 작은 주문입니다.")
        val fxBid = fx.bids.firstOrNull()?.price ?: throw QuoteUnavailable("테더 매수 호가가 없습니다.")
        return ExecutionQuote(gross, fee, rate, if (buy) terms.asset else quoteAsset,
            received - fee, fxBid, minOf(book.time, fx.time))
    }
}
