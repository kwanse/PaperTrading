package com.papertrading.trading

import com.papertrading.member.loginRequired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.ResultSet
import java.util.UUID

internal fun BigDecimal.decimalText(): String = stripTrailingZeros().toPlainString()

data class Balance(
    val asset: String,
    val quantity: BigDecimal,
    val costUsdt: BigDecimal,
    val realizedUsdt: BigDecimal,
    val soldCostUsdt: BigDecimal = ZERO,
    val feesUsdt: BigDecimal = ZERO,
    val fundUnits: BigDecimal = ZERO,
) {
    fun view() = BalanceView(asset, quantity.decimalText(), costUsdt.decimalText(), realizedUsdt.decimalText())
}

data class BalanceView(val asset: String, val quantity: String, val costUsdt: String, val realizedUsdt: String)

internal fun readBalance(row: ResultSet) = Balance(
    row.getString("asset"), row.getBigDecimal("quantity"),
    row.getBigDecimal("cost_usdt"), row.getBigDecimal("realized_usdt"),
    row.getBigDecimal("sold_cost_usdt"), row.getBigDecimal("fees_usdt"), row.getBigDecimal("fund_units"),
)

@Repository
class PaperBalances(private val jdbc: JdbcClient) {
    fun lockCash(member: UUID): Boolean =
        jdbc.sql("SELECT member_id FROM paper_balances WHERE member_id = ? AND asset = 'USDT' FOR UPDATE")
            .param(member).query(UUID::class.java).optional().isPresent

    fun forMember(member: UUID): List<Balance> =
        jdbc.sql("SELECT * FROM paper_balances WHERE member_id = ? ORDER BY asset")
            .param(member).query { row, _ -> readBalance(row) }.list()
            .ifEmpty { throw loginRequired() }

    fun reserved(member: UUID, except: UUID? = null): Map<String, BigDecimal> =
        jdbc.sql("""
            SELECT reserved_asset, SUM(reserved_quantity) AS quantity FROM paper_open_orders
            WHERE member_id = ? AND (CAST(? AS uuid) IS NULL OR request_id <> ?) GROUP BY reserved_asset
        """.trimIndent()).params(listOf(member, except, except))
            .query { row, _ -> row.getString("reserved_asset") to row.getBigDecimal("quantity") }.list().toMap()
}
