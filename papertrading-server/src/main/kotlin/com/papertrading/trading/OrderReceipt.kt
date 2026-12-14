package com.papertrading.trading

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.papertrading.market.QuoteCurrency
import java.time.Instant
import java.util.UUID

enum class OrderStatus { FILLED, OPEN, PARTIALLY_FILLED, REJECTED, CANCELED }

data class OrderRequest(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String? = null,
    val amount: String? = null, val market: QuoteCurrency = QuoteCurrency.USDT,
    val amountCurrency: QuoteCurrency? = null, val limitPriceUsdt: String? = null,
) {
    // An old client sending limitPriceKrw must never accidentally place a market order.
    @JsonAnySetter
    fun rejectUnknownField(field: String, @Suppress("UNUSED_PARAMETER") value: Any?) {
        throw IllegalArgumentException("지원하지 않는 주문 필드입니다: $field")
    }

    fun terms() = OrderTerms(asset, side, quantity, amount, market, amountCurrency ?: market)
}

data class Receipt(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String,
    val filled: Boolean, val message: String, val settledAt: Instant,
    val quote: QuoteView?, val feeUsdt: String,
    val amount: String? = null, val market: QuoteCurrency = QuoteCurrency.USDT,
    val amountCurrency: QuoteCurrency = market,
    val status: OrderStatus = if (filled) OrderStatus.FILLED else OrderStatus.REJECTED,
    val limitPriceUsdt: String? = null, val submittedAt: Instant = settledAt,
    val version: Int = 1, val requestedQuantity: String? = null,
    val remainingQuantity: String? = null, val remainingAmount: String? = null,
    val canceledQuantity: String? = null, val canceledAmount: String? = null,
    val exactGross: String? = null, val lastFillQuantity: String = "0",
) {
    fun active() = status == OrderStatus.OPEN || status == OrderStatus.PARTIALLY_FILLED
    fun pair() = asset + "USDT"

    fun cancel(now: Instant) = copy(status = OrderStatus.CANCELED, settledAt = now, version = version + 1,
        canceledQuantity = remainingQuantity, canceledAmount = remainingAmount,
        remainingQuantity = remainingQuantity?.let { "0" }, remainingAmount = remainingAmount?.let { "0" },
        message = if (quantity.toBigDecimal().signum() > 0) "부분 체결 후 잔여 취소" else "주문 취소",
        lastFillQuantity = "0")

    internal fun execute(plan: FillPlan, now: Instant): Receipt {
        val fill = plan.aggregate()
        val cumulative = quantity.toBigDecimal() + fill.quantity
        val gross = quote?.amount.number() + fill.gross
        val feeInTether = plan.feeUsdt()
        val left = if (plan.complete) "0" else plan.remaining.decimalText()
        val state = when {
            plan.complete -> OrderStatus.FILLED
            limitPriceUsdt == null -> OrderStatus.CANCELED
            else -> OrderStatus.PARTIALLY_FILLED
        }
        val canceled = state == OrderStatus.CANCELED
        val totals = fill.view().copy(quantity = cumulative.decimalText(), amount = gross.decimalText(),
            price = gross.average(cumulative).decimalText(), spent = (quote?.spent.number() + fill.spent).decimalText(),
            received = (quote?.received.number() + fill.received).decimalText(),
            fee = (quote?.fee.number() + fill.fee).decimalText())
        return copy(quantity = cumulative.decimalText(), quote = totals,
            exactGross = (exactGross.number() + plan.legs.sumOf { it.price * it.quote.quantity }).decimalText(),
            filled = state == OrderStatus.FILLED, status = state, settledAt = now, version = version + 1,
            message = when (state) {
                OrderStatus.FILLED -> "체결 완료"
                OrderStatus.CANCELED -> "부분 체결 후 잔여 취소"
                else -> "부분 체결"
            }, feeUsdt = (feeUsdt.toBigDecimal() + feeInTether).decimalText(),
            lastFillQuantity = fill.quantity.decimalText(),
            remainingQuantity = (if (canceled) "0" else left).takeIf { amount == null },
            remainingAmount = (if (canceled) "0" else left).takeIf { amount != null },
            canceledQuantity = left.takeIf { canceled && amount == null }, canceledAmount = left.takeIf { canceled && amount != null })
    }
}

private fun String?.number() = this?.toBigDecimal() ?: ZERO
