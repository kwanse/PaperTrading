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
    val costKrw: BigDecimal,
    val realizedKrw: BigDecimal,
) {
    fun view() = BalanceView(asset, quantity.decimalText(), costKrw.decimalText(), realizedKrw.decimalText())
}

data class BalanceView(val asset: String, val quantity: String, val costKrw: String, val realizedKrw: String)

internal fun readBalance(row: ResultSet) = Balance(
    row.getString("asset"), row.getBigDecimal("quantity"),
    row.getBigDecimal("cost_krw"), row.getBigDecimal("realized_krw"),
)

@Repository
class PaperBalances(private val jdbc: JdbcClient) {
    fun forMember(member: UUID): List<Balance> =
        jdbc.sql("SELECT * FROM paper_balances WHERE member_id = ? ORDER BY asset")
            .param(member).query { row, _ -> readBalance(row) }.list()
            .ifEmpty { throw loginRequired() }
}
