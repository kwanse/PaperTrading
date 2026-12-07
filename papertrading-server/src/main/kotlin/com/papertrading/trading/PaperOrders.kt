package com.papertrading.trading

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.market.QuoteCurrency
import com.papertrading.member.loginRequired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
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
    val amountCurrency: QuoteCurrency? = null, val limitPriceKrw: String? = null,
) {
    fun terms() = OrderTerms(asset, side, quantity, amount, market, amountCurrency ?: market)
}

enum class OrderStatus { FILLED, OPEN, REJECTED, CANCELED }

data class Receipt(
    val requestId: UUID, val asset: String, val side: Side, val quantity: String,
    val filled: Boolean, val message: String, val settledAt: Instant,
    val quote: QuoteView?, val feeUsdt: String, val feeKrw: String,
    val amount: String? = null, val market: QuoteCurrency = defaultMarket(asset),
    val amountCurrency: QuoteCurrency = market,
    val status: OrderStatus = if (filled) OrderStatus.FILLED else OrderStatus.REJECTED,
    val limitPriceKrw: String? = null, val submittedAt: Instant = settledAt,
)

private data class OpenOrder(val member: UUID, val receipt: Receipt, val price: BigDecimal, val amount: BigDecimal?) {
    fun terms() = OrderTerms(receipt.asset, receipt.side, receipt.quantity.takeIf { amount == null },
        amount?.decimalText(), receipt.market, receipt.market)
}

private data class Posting(val balance: Balance, val disposal: Boolean, val profit: BigDecimal)

@Service
class PaperOrders(
    private val jdbc: JdbcClient, private val balances: PaperBalances, private val quotes: TradingQuotes,
    private val transactions: TransactionTemplate, private val mapper: ObjectMapper, private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun submit(member: UUID, order: OrderRequest): Receipt {
        val terms = order.terms()
        val requested = terms.requested()
        previous(member, order)?.let { return it }
        val limitPrice = order.limitPriceKrw?.let {
            require(decimalInput.matches(it) && it.toBigDecimal().signum() > 0) { "유효한 원화 지정가를 입력하세요." }
            it.toBigDecimal()
        }
        val limit = limitPrice?.let { quotes.prepareLimit(terms, it) }
        val executionTerms = limit?.amount?.let {
            terms.copy(amount = it.decimalText(), amountCurrency = terms.market)
        } ?: terms
        var reason = ""
        val quote = try {
            quotes.capture(executionTerms, limit?.price)
        } catch (failure: QuoteUnavailable) {
            reason = failure.message.orEmpty()
            null
        }

        return transactions.execute {
            lockAccount(member)
            previous(member, order)?.let { return@execute it }
            val now = clock.instant()
            val account = availableAccount(member)
            val reservedAsset = if (terms.side == Side.BUY) terms.market.name else terms.asset
            val canReserve = limit == null || (account[reservedAsset]?.quantity ?: ZERO) >= limit.reserve
            val execution = quote?.takeIf { fresh(it, now) && canReserve }
            val postings = execution?.let { postings(member, account, terms, it) }
            val status = when {
                postings != null -> OrderStatus.FILLED
                limit != null && canReserve && execution == null -> OrderStatus.OPEN
                else -> OrderStatus.REJECTED
            }
            val message = when {
                status == OrderStatus.FILLED -> "체결 완료"
                status == OrderStatus.OPEN -> "지정가 주문 접수 · 미체결"
                !canReserve || execution != null -> "주문 가능 잔액이 부족합니다."
                quote == null -> reason
                else -> "호가가 만료되었습니다."
            }
            val initial = Receipt(order.requestId, order.asset, order.side,
                requested.decimalText().takeIf { order.quantity != null } ?: "0", false, message, now, null, "0", "0",
                requested.decimalText().takeIf { order.amount != null }, order.market, terms.amountCurrency,
                status, limitPrice?.decimalText())
            val receipt = if (postings != null) filledReceipt(initial, execution, now) else initial
            record(member, receipt)
            if (status == OrderStatus.OPEN && limit != null) {
                jdbc.sql("""
                    INSERT INTO paper_open_orders
                        (member_id, request_id, limit_price, quote_amount, reserved_asset, reserved_quantity)
                    VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent()).params(member, order.requestId, limit.price, limit.amount, reservedAsset, limit.reserve)
                    .update()
            }
            postings?.forEach { post(member, receipt, it) }
            receipt
        }!!
    }

    private fun fresh(quote: ExecutionQuote, now: Instant) =
        now.toEpochMilli() - quote.observedAt in 0..QUOTE_LIFETIME_MS

    // Reservations affect affordability. Settlement still posts to the full ledger balance.
    private fun availableAccount(member: UUID, except: UUID? = null): Map<String, Balance> {
        val reservations = balances.reserved(member, except)
        return balances.forMember(member).associate { balance ->
            balance.asset to balance.copy(quantity = balance.quantity - (reservations[balance.asset] ?: ZERO))
        }
    }

    private fun filledReceipt(receipt: Receipt, quote: ExecutionQuote, now: Instant): Receipt {
        val feeUsdt = quote.feeUsdt()
        val feeKrw = if (quote.feeAsset == "KRW") quote.fee else feeUsdt * quote.fxBid
        return receipt.copy(quantity = quote.quantity.decimalText(), filled = true, status = OrderStatus.FILLED,
            message = "체결 완료", settledAt = now, quote = quote.view(),
            feeUsdt = feeUsdt.decimalText(), feeKrw = feeKrw.decimalText())
    }

    @Scheduled(fixedDelay = 1000)
    fun matchOpenOrders() {
        val open = jdbc.sql("""
            SELECT p.member_id, o.receipt, p.limit_price, p.quote_amount
            FROM paper_open_orders p JOIN paper_orders o USING (member_id, request_id)
            ORDER BY p.last_checked_at NULLS FIRST, o.settled_at, p.request_id LIMIT 100
        """.trimIndent()).query { row, _ ->
            OpenOrder(row.getObject(1, UUID::class.java), mapper.readValue(row.getString(2), Receipt::class.java),
                row.getBigDecimal(3), row.getBigDecimal(4))
        }.list()
        open.forEach { order ->
            try {
                match(order)
            } catch (failure: RuntimeException) {
                logger.warn("미체결 주문 확인 실패: {}", order.receipt.requestId, failure)
            }
        }
    }

    private fun match(order: OpenOrder) {
        val terms = order.terms()
        val quote = try {
            quotes.capture(terms, order.price)
        } catch (_: QuoteUnavailable) {
            null
        } catch (_: IllegalArgumentException) {
            // A previously supported pair may be temporarily absent from the catalog.
            null
        }
        transactions.executeWithoutResult {
            lockAccount(order.member)
            val id = order.receipt.requestId
            val now = clock.instant()
            val active = jdbc.sql("""
                UPDATE paper_open_orders SET last_checked_at = ? WHERE member_id = ? AND request_id = ?
            """.trimIndent()).params(now.atOffset(ZoneOffset.UTC), order.member, id).update()
            if (active == 0 || quote == null || !fresh(quote, now)) return@executeWithoutResult
            val account = availableAccount(order.member, id)
            val postings = postings(order.member, account, terms, quote) ?: return@executeWithoutResult
            val receipt = filledReceipt(order.receipt, quote, now)
            close(order.member, receipt)
            postings.forEach { post(order.member, receipt, it) }
        }
    }

    fun result(member: UUID, id: UUID): Receipt =
        findReceipt(member, id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "주문이 없습니다.")

    fun cancel(member: UUID, id: UUID): Receipt = transactions.execute {
        lockAccount(member)
        val receipt = result(member, id)
        if (receipt.status != OrderStatus.OPEN) return@execute receipt
        receipt.copy(status = OrderStatus.CANCELED, message = "주문 취소", settledAt = clock.instant())
            .also { close(member, it) }
    }!!

    private fun close(member: UUID, receipt: Receipt) {
        jdbc.sql("DELETE FROM paper_open_orders WHERE member_id = ? AND request_id = ?")
            .params(member, receipt.requestId).update()
        jdbc.sql("""
            UPDATE paper_orders SET quantity = ?, filled = ?, settled_at = ?, receipt = CAST(? AS jsonb)
            WHERE member_id = ? AND request_id = ?
        """.trimIndent()).params(receipt.quantity.toBigDecimal(), receipt.filled,
            receipt.settledAt.atOffset(ZoneOffset.UTC), mapper.writeValueAsString(receipt), member, receipt.requestId).update()
    }

    private fun lockAccount(member: UUID) {
        jdbc.sql("SELECT member_id FROM paper_balances WHERE member_id = ? AND asset = 'KRW' FOR UPDATE")
            .param(member).query(UUID::class.java).optional().orElseThrow(::loginRequired)
    }

    private fun findReceipt(member: UUID, id: UUID): Receipt? =
        jdbc.sql("SELECT receipt FROM paper_orders WHERE member_id = ? AND request_id = ?")
            .params(member, id).query { row, _ -> mapper.readValue(row.getString(1), Receipt::class.java) }
            .optional().orElse(null)

    private fun previous(member: UUID, order: OrderRequest): Receipt? {
        val receipt = findReceipt(member, order.requestId) ?: return null
        val sameLimit = if (receipt.limitPriceKrw == null) order.limitPriceKrw == null
            else order.limitPriceKrw?.toBigDecimalOrNull()?.compareTo(receipt.limitPriceKrw.toBigDecimal()) == 0
        if (!sameLimit || receipt.asset != order.asset || receipt.side != order.side ||
            receipt.market != order.market || receipt.amountCurrency != (order.amountCurrency ?: order.market) || (receipt.amount == null) != (order.amount == null) ||
            (receipt.amount ?: receipt.quantity).toBigDecimal().compareTo(order.terms().requested()) != 0) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "같은 주문 ID로 주문 내용을 바꿀 수 없습니다.")
        }
        return receipt
    }

    private fun postings(member: UUID, available: Map<String, Balance>, terms: OrderTerms, quote: ExecutionQuote): List<Posting>? {
        val won = terms.market == QuoteCurrency.KRW
        val quoteAsset = terms.market.name
        val buy = terms.side == Side.BUY
        val debitAsset = if (buy) quoteAsset else terms.asset
        val creditAsset = if (buy) terms.asset else quoteAsset
        val spent = quote.spent
        if ((available[debitAsset]?.quantity ?: ZERO) < spent) return null
        val account = balances.forMember(member).associateBy { it.asset }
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
