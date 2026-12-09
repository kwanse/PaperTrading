package com.papertrading.trading

import com.fasterxml.jackson.annotation.JsonProperty
import com.papertrading.market.QuoteCurrency
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class OrderStatus { FILLED, OPEN, PARTIALLY_FILLED, REJECTED, CANCELED }

data class OrderRequest(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String? = null,
    val amount: String? = null, val market: QuoteCurrency = defaultMarket(asset),
    val amountCurrency: QuoteCurrency? = null, val limitPriceKrw: String? = null,
) {
    fun terms() = OrderTerms(asset, side, quantity, amount, market, amountCurrency ?: market)
}

data class Receipt(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String,
    val filled: Boolean, val message: String, val settledAt: Instant,
    val quote: QuoteView?, val feeUsdt: String, val feeKrw: String,
    val amount: String? = null, val market: QuoteCurrency = defaultMarket(asset),
    val amountCurrency: QuoteCurrency = market,
    val status: OrderStatus = if (filled) OrderStatus.FILLED else OrderStatus.REJECTED,
    val limitPriceKrw: String? = null, val submittedAt: Instant = settledAt,
    val version: Int = 1, val requestedQuantity: String? = null,
    val remainingQuantity: String? = null, val remainingAmount: String? = null,
    val canceledQuantity: String? = null, val canceledAmount: String? = null,
    val budgetRateKrw: String? = null, val exactGross: String? = null, val grossKrw: String? = null, val lastFillQuantity: String = "0",
) {
    @get:JsonProperty(access = JsonProperty.Access.READ_ONLY)
    val averagePriceKrw: String?
        get() = grossKrw?.toBigDecimal()?.average(quantity.toBigDecimal())?.decimalText()

    fun active() = status == OrderStatus.OPEN || status == OrderStatus.PARTIALLY_FILLED
    fun pair() = market.pairFor(asset)

    fun cancel(now: Instant) = copy(status = OrderStatus.CANCELED, settledAt = now, version = version + 1,
        canceledQuantity = remainingQuantity, canceledAmount = remainingAmount,
        remainingQuantity = remainingQuantity?.let { "0" }, remainingAmount = remainingAmount?.let { "0" },
        message = if (quantity.toBigDecimal().signum() > 0) "부분 체결 후 잔여 취소" else "주문 취소",
        lastFillQuantity = "0")

    internal fun execute(plan: FillPlan, now: Instant): Receipt {
        val fill = plan.aggregate()
        val cumulative = quantity.toBigDecimal() + fill.quantity
        val gross = quote?.amount.number() + fill.gross
        val won = market == QuoteCurrency.KRW
        val value = grossKrw.number() + fill.gross * (if (won) BigDecimal.ONE else fill.fxBid)
        val feeInTether = plan.legs.sumOf { it.quote.feeUsdt() }
        val feeInWon = if (fill.feeAsset == "KRW") fill.fee else feeInTether * fill.fxBid
        val left = if (plan.complete) "0" else plan.remaining.decimalText()
        val state = when {
            plan.complete -> OrderStatus.FILLED
            limitPriceKrw == null -> OrderStatus.CANCELED
            else -> OrderStatus.PARTIALLY_FILLED
        }
        val canceled = state == OrderStatus.CANCELED
        val totals = fill.view().copy(quantity = cumulative.decimalText(), amount = gross.decimalText(),
            price = gross.average(cumulative).decimalText(), spent = (quote?.spent.number() + fill.spent).decimalText(),
            received = (quote?.received.number() + fill.received).decimalText(),
            fee = (quote?.fee.number() + fill.fee).decimalText())
        return copy(quantity = cumulative.decimalText(), quote = totals, grossKrw = value.decimalText(),
            budgetRateKrw = budgetRateKrw ?: (if (won) BigDecimal.ONE else fill.fxBid).decimalText(),
            exactGross = (exactGross.number() + plan.legs.sumOf { it.price * it.quote.quantity }).decimalText(),
            filled = state == OrderStatus.FILLED, status = state, settledAt = now, version = version + 1,
            message = when (state) {
                OrderStatus.FILLED -> "체결 완료"
                OrderStatus.CANCELED -> "부분 체결 후 잔여 취소"
                else -> "부분 체결"
            }, feeUsdt = (feeUsdt.toBigDecimal() + feeInTether).decimalText(),
            feeKrw = (feeKrw.toBigDecimal() + feeInWon).decimalText(), lastFillQuantity = fill.quantity.decimalText(),
            remainingQuantity = (if (canceled) "0" else left).takeIf { amount == null },
            remainingAmount = (if (canceled) "0" else left).takeIf { amount != null },
            canceledQuantity = left.takeIf { canceled && amount == null }, canceledAmount = left.takeIf { canceled && amount != null })
    }
}

private fun String?.number() = this?.toBigDecimal() ?: ZERO
