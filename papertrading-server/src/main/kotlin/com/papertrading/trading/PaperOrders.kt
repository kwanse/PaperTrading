package com.papertrading.trading

import com.papertrading.market.QuoteCurrency
import com.papertrading.member.loginRequired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class QueuedOrder(val member: UUID, val id: UUID, val pair: String, val side: Side,
                       val price: BigDecimal, val priority: Long)
data class RemovedOrder(val member: UUID, val id: UUID, val pair: String)
private data class Posting(val balance: Balance, val disposal: Boolean, val profit: BigDecimal)

@Service
class PaperOrders(
    private val jdbc: JdbcClient, private val balances: PaperBalances, private val quotes: TradingQuotes,
    private val transactions: TransactionTemplate, private val ledger: OrderLedger, private val clock: Clock,
    private val events: ApplicationEventPublisher? = null, private val timings: OrderTimings? = null,
) {

    fun preview(member: UUID, terms: OrderTerms): QuoteView {
        val used = ledger.used(member, terms.market.pairFor(terms.asset), terms.side)
        return quotes.plan(terms, null, used).aggregate().view()
    }

    fun submit(member: UUID, order: OrderRequest): Receipt {
        val terms = order.terms()
        val requested = terms.requested().decimalText()
        val price = order.limitPriceKrw?.let {
            require(decimalInput.matches(it) && it.toBigDecimal().signum() > 0) { "유효한 원화 지정가를 입력하세요." }
            it.toBigDecimal()
        }
        return transactions.execute {
            if (!lockAccount(member)) throw loginRequired()
            previous(member, order)?.let { return@execute it }
            val now = clock.instant()
            val initial = Receipt(order.requestId, terms.asset, terms.side, "0", false, "주문 접수", now, null, "0", "0",
                requested.takeIf { terms.amount != null }, terms.market, terms.amountCurrency, OrderStatus.OPEN,
                price?.decimalText(), requestedQuantity = requested.takeIf { terms.quantity != null })
            val account = balances.forMember(member).associateBy { it.asset }
            val asset = if (terms.side == Side.BUY) terms.market.name else terms.asset
            val available = (account[asset]?.quantity ?: ZERO) - (balances.reserved(member)[asset] ?: ZERO)
            if (price != null) {
                val limit = quotes.prepareLimit(terms, price)
                if (available < limit.reserve) return@execute reject(member, initial, "주문 가능 잔액이 부족합니다.")
                val receipt = initial.copy(remainingQuantity = initial.requestedQuantity, budgetRateKrw = limit.fx.decimalText(),
                    remainingAmount = limit.amount?.decimalText(), message = "지정가 주문 접수 · 미체결")
                ledger.save(member, receipt)
                val priority = jdbc.sql("""
                    INSERT INTO paper_open_orders(member_id, request_id, limit_price, quote_amount, reserved_asset, reserved_quantity)
                    VALUES (?, ?, ?, ?, ?, ?) RETURNING priority
                """.trimIndent()).params(member, order.requestId, limit.price, limit.amount, asset, limit.reserve)
                    .query(Long::class.java).single()
                events?.publishEvent(QueuedOrder(member, order.requestId, receipt.pair(), terms.side, limit.price, priority))
                return@execute receipt
            }
            val plan = try {
                quotes.plan(terms, null, ledger.used(member, initial.pair(), terms.side))
            } catch (failure: QuoteUnavailable) {
                return@execute reject(member, initial, failure.message.orEmpty())
            }
            val execution = plan.aggregate()
            val required = when {
                terms.side == Side.SELL -> terms.requested()
                terms.amount != null && !plan.complete -> {
                    val gross = execution.gross + plan.remaining
                    gross + if (terms.market == QuoteCurrency.KRW) (gross * execution.rate).setScale(8, RoundingMode.HALF_UP) else ZERO
                }
                else -> execution.spent
            }
            if (available < required) return@execute reject(member, initial, "주문 가능 잔액이 부족합니다.")
            settle(member, initial.copy(version = 0), terms, plan, account)
        }!!
    }

    private fun reject(member: UUID, receipt: Receipt, reason: String) =
        receipt.copy(status = OrderStatus.REJECTED, message = reason).also { ledger.save(member, it) }

    internal fun queued(): List<QueuedOrder> = jdbc.sql("""
        SELECT p.*, o.asset, o.side, o.receipt->>'market' AS market FROM paper_open_orders p
        JOIN paper_orders o USING(member_id, request_id) ORDER BY p.priority
    """.trimIndent()).query { row, _ ->
        val asset = row.getString("asset")
        val pair = if (row.getString("market") == "KRW") "KRW-$asset" else asset + "USDT"
        QueuedOrder(row.getObject("member_id", UUID::class.java), row.getObject("request_id", UUID::class.java),
            pair, Side.valueOf(row.getString("side")), row.getBigDecimal("limit_price"), row.getLong("priority"))
    }.list()

    internal fun match(order: QueuedOrder): Boolean = transactions.execute {
        if (!lockAccount(order.member)) return@execute false
        val receipt = ledger.receipt(order.member, order.id) ?: return@execute false
        if (!receipt.active()) return@execute false
        val terms = OrderTerms(receipt.asset, receipt.side, receipt.remainingQuantity,
            receipt.remainingAmount, receipt.market, receipt.market)
        val plan = try {
            quotes.plan(terms, order.price, ledger.used(order.member, order.pair, order.side), receipt)
        } catch (_: QuoteUnavailable) {
            return@execute true
        }
        val account = balances.forMember(order.member).associateBy { it.asset }
        val updated = settle(order.member, receipt, terms, plan, account)
        if (!updated.active()) {
            removeReservation(order.member, updated)
        } else {
            val remaining = updated.remainingAmount?.toBigDecimal()
            val reserve = if (terms.side == Side.SELL) plan.remaining else {
                val spentGross = updated.quote!!.amount.toBigDecimal()
                val maxGross = remaining?.plus(spentGross) ?: (updated.exactGross!!.toBigDecimal()
                    + plan.remaining * order.price).setScale(8, RoundingMode.UP)
                val feeLeft = if (terms.market == QuoteCurrency.KRW)
                    (maxGross * plan.legs.first().quote.rate).setScale(8, RoundingMode.HALF_UP) - updated.quote.fee.toBigDecimal()
                else ZERO
                maxGross - spentGross + feeLeft
            }
            jdbc.sql("UPDATE paper_open_orders SET quote_amount = ?, reserved_quantity = ? WHERE member_id = ? AND request_id = ?")
                .params(remaining, reserve, order.member, order.id).update()
        }
        updated.active()
    }!!

    private fun settle(member: UUID, receipt: Receipt, terms: OrderTerms, plan: FillPlan, account: Map<String, Balance>): Receipt {
        val updated = receipt.execute(plan, clock.instant())
        ledger.save(member, updated)
        ledger.recordFills(member, updated, plan)
        timings?.track(member, updated, plan.receivedAt)
        postings(account, terms, plan.aggregate()).forEach { post(member, updated, it) }
        return updated
    }

    fun result(member: UUID, id: UUID): Receipt =
        ledger.receipt(member, id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "주문이 없습니다.")

    fun cancel(member: UUID, id: UUID): Receipt = transactions.execute {
        if (!lockAccount(member)) throw loginRequired()
        val receipt = result(member, id)
        if (!receipt.active()) return@execute receipt
        receipt.cancel(clock.instant()).also {
            ledger.save(member, it)
            removeReservation(member, it)
        }
    }!!

    private fun removeReservation(member: UUID, receipt: Receipt) {
        jdbc.sql("DELETE FROM paper_open_orders WHERE member_id = ? AND request_id = ?")
            .params(member, receipt.requestId).update()
        events?.publishEvent(RemovedOrder(member, receipt.requestId, receipt.pair()))
    }

    private fun lockAccount(member: UUID): Boolean =
        jdbc.sql("SELECT member_id FROM paper_balances WHERE member_id = ? AND asset = 'KRW' FOR UPDATE")
            .param(member).query(UUID::class.java).optional().isPresent

    private fun previous(member: UUID, order: OrderRequest): Receipt? {
        val receipt = ledger.receipt(member, order.requestId) ?: return null
        val sameLimit = if (receipt.limitPriceKrw == null) order.limitPriceKrw == null
            else order.limitPriceKrw?.toBigDecimalOrNull()?.compareTo(receipt.limitPriceKrw.toBigDecimal()) == 0
        if (!sameLimit || receipt.asset != order.asset || receipt.side != order.side ||
            receipt.market != order.market || receipt.amountCurrency != (order.amountCurrency ?: order.market) || (receipt.amount == null) != (order.amount == null) ||
            (receipt.amount ?: receipt.requestedQuantity!!).toBigDecimal().compareTo(order.terms().requested()) != 0) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "같은 주문 ID로 주문 내용을 바꿀 수 없습니다.")
        }
        return receipt
    }

    private fun postings(account: Map<String, Balance>, terms: OrderTerms, quote: ExecutionQuote): List<Posting> {
        val won = terms.market == QuoteCurrency.KRW
        val quoteAsset = terms.market.name
        val buy = terms.side == Side.BUY
        val debitAsset = if (buy) quoteAsset else terms.asset
        val creditAsset = if (buy) terms.asset else quoteAsset
        val spent = quote.spent
        val debit = account.getValue(debitAsset)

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

    private fun post(member: UUID, receipt: Receipt, posting: Posting) {
        val balance = posting.balance
        jdbc.sql("""
            INSERT INTO paper_balances (member_id, asset, quantity, cost_krw, realized_krw) VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (member_id, asset) DO UPDATE SET quantity = excluded.quantity,
                cost_krw = excluded.cost_krw, realized_krw = excluded.realized_krw
        """.trimIndent()).params(member, balance.asset, balance.quantity, balance.costKrw, balance.realizedKrw).update()
        jdbc.sql("""
            INSERT INTO paper_entries (member_id, request_id, asset, settled_at, disposal,
                                       quantity, cost_krw, realized_krw, realized_change, order_version)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()).params(member, receipt.requestId, balance.asset, receipt.settledAt.atOffset(ZoneOffset.UTC),
            posting.disposal, balance.quantity, balance.costKrw, balance.realizedKrw, posting.profit, receipt.version).update()
    }

    fun history(member: UUID) = ledger.history(member)
}
