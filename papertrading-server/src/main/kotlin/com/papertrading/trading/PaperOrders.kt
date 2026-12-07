package com.papertrading.trading

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.market.QuoteCurrency
import com.papertrading.member.loginRequired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class OrderRequest(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String? = null,
    val amount: String? = null, val market: QuoteCurrency = defaultMarket(asset),
    val amountCurrency: QuoteCurrency? = null,
) {
    fun terms() = OrderTerms(asset, side, quantity, amount, market, amountCurrency ?: market)
}

data class Receipt(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String,
    val filled: Boolean, val message: String, val settledAt: Instant,
    val quote: QuoteView?, val feeUsdt: String, val feeKrw: String,
    val amount: String? = null, val market: QuoteCurrency = defaultMarket(asset),
    val amountCurrency: QuoteCurrency = market,
)

private data class Posting(val balance: Balance, val disposal: Boolean, val profit: BigDecimal)

@Service
class PaperOrders(
    private val jdbc: JdbcClient, private val balances: PaperBalances, private val quotes: TradingQuotes,
    private val transactions: TransactionTemplate, private val mapper: ObjectMapper, private val clock: Clock,
) {
    fun submit(member: UUID, order: OrderRequest): Receipt {
        val terms = order.terms()
        val requested = terms.requested()
        previous(member, order)?.let { return it }
        var reason = ""
        val quote = try {
            quotes.capture(terms)
        } catch (failure: QuoteUnavailable) {
            reason = failure.message.orEmpty()
            null
        }

        return transactions.execute {
            lockAccount(member)
            previous(member, order)?.let { return@execute it }
            val now = clock.instant()
            val account = balances.forMember(member).associateBy { it.asset }
            val postings = if (quote != null && now.toEpochMilli() - quote.observedAt in 0..QUOTE_LIFETIME_MS) {
                postings(account, terms, quote)
            } else null
            val filled = postings != null
            val message = when {
                filled -> "체결 완료"
                quote == null -> reason
                now.toEpochMilli() - quote.observedAt !in 0..QUOTE_LIFETIME_MS -> "호가가 만료되었습니다."
                else -> "주문 가능 잔액이 부족합니다."
            }
            val execution = quote?.takeIf { filled }
            val feeUsdt = execution?.feeUsdt() ?: ZERO
            val feeKrw = if (execution?.feeAsset == "KRW") execution.fee else feeUsdt * (execution?.fxBid ?: ZERO)
            val quantity = execution?.quantity ?: order.quantity?.toBigDecimal() ?: ZERO
            val receipt = Receipt(order.requestId, order.asset, order.side, quantity.decimalText(), filled, message,
                now, execution?.view(), feeUsdt.decimalText(), feeKrw.decimalText(),
                requested.decimalText().takeIf { order.amount != null }, order.market, terms.amountCurrency)
            record(member, receipt)
            postings?.forEach { post(member, receipt, it) }
            receipt
        }!!
    }

    private fun lockAccount(member: UUID) {
        jdbc.sql("SELECT member_id FROM paper_balances WHERE member_id = ? AND asset = 'KRW' FOR UPDATE")
            .param(member).query(UUID::class.java).optional().orElseThrow(::loginRequired)
    }

    private fun previous(member: UUID, order: OrderRequest): Receipt? {
        val receipt = jdbc.sql("SELECT receipt FROM paper_orders WHERE member_id = ? AND request_id = ?")
            .params(member, order.requestId).query { row, _ -> mapper.readValue(row.getString(1), Receipt::class.java) }
            .optional().orElse(null) ?: return null
        if (receipt.asset != order.asset || receipt.side != order.side ||
            receipt.market != order.market || receipt.amountCurrency != (order.amountCurrency ?: order.market) || (receipt.amount == null) != (order.amount == null) ||
            (receipt.amount ?: receipt.quantity).toBigDecimal().compareTo(order.terms().requested()) != 0) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "같은 주문 ID로 주문 내용을 바꿀 수 없습니다.")
        }
        return receipt
    }

    private fun postings(account: Map<String, Balance>, terms: OrderTerms, quote: ExecutionQuote): List<Posting>? {
        val won = terms.market == QuoteCurrency.KRW
        val quoteAsset = terms.market.name
        val buy = terms.side == Side.BUY
        val debitAsset = if (buy) quoteAsset else terms.asset
        val creditAsset = if (buy) terms.asset else quoteAsset
        val spent = quote.spent
        val debit = account[debitAsset] ?: return null
        if (debit.quantity < spent) return null

        val grossKrw = if (won) quote.gross else quote.gross * quote.fxBid
        val creditCost = when {
            buy && won -> spent
            buy -> grossKrw
            won -> quote.received
            else -> quote.received * quote.fxBid
        }
        val released = if (debit.quantity.compareTo(spent) == 0) debit.costKrw
            else (debit.costKrw * spent).divide(debit.quantity, 24, RoundingMode.DOWN)
        val proceeds = if (buy) grossKrw else creditCost
        val profit = if (debitAsset == "KRW") ZERO else proceeds - released
        val remaining = debit.copy(quantity = debit.quantity - spent, costKrw = debit.costKrw - released,
            realizedKrw = debit.realizedKrw + profit)
        val credit = account[creditAsset] ?: Balance(creditAsset, ZERO, ZERO, ZERO)
        val acquired = credit.copy(quantity = credit.quantity + quote.received, costKrw = credit.costKrw + creditCost)
        return listOf(Posting(remaining, debitAsset != "KRW", profit), Posting(acquired, false, ZERO))
    }

    private fun record(member: UUID, receipt: Receipt) {
        jdbc.sql("""
            INSERT INTO paper_orders (member_id, request_id, asset, side, quantity, filled, settled_at, receipt)
            VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
        """.trimIndent()).params(member, receipt.requestId, receipt.asset, receipt.side.name,
            receipt.quantity.toBigDecimal(), receipt.filled, receipt.settledAt.atOffset(ZoneOffset.UTC),
            mapper.writeValueAsString(receipt)).update()
    }

    private fun post(member: UUID, receipt: Receipt, posting: Posting) {
        val balance = posting.balance
        jdbc.sql("""
            INSERT INTO paper_balances (member_id, asset, quantity, cost_krw, realized_krw) VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (member_id, asset) DO UPDATE SET quantity = excluded.quantity,
                cost_krw = excluded.cost_krw, realized_krw = excluded.realized_krw
        """.trimIndent()).params(member, balance.asset, balance.quantity, balance.costKrw, balance.realizedKrw).update()
        jdbc.sql("""
            INSERT INTO paper_entries (member_id, request_id, asset, settled_at, disposal,
                                       quantity, cost_krw, realized_krw, realized_change)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()).params(member, receipt.requestId, balance.asset, receipt.settledAt.atOffset(ZoneOffset.UTC),
            posting.disposal, balance.quantity, balance.costKrw, balance.realizedKrw, posting.profit).update()
    }

    fun history(member: UUID): List<Receipt> =
        jdbc.sql("SELECT receipt FROM paper_orders WHERE member_id = ? ORDER BY settled_at DESC, request_id")
            .param(member).query { row, _ -> mapper.readValue(row.getString(1), Receipt::class.java) }.list()
}
