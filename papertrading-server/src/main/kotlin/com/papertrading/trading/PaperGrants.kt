package com.papertrading.trading

import com.papertrading.member.loginRequired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.UUID

data class UsdtGrant(val id: UUID, val amount: BigDecimal)

@Service
class PaperGrants(
    private val jdbc: JdbcClient, private val balances: PaperBalances, private val portfolio: PaperPortfolio,
) {
    @Transactional
    fun credit(member: UUID, grant: UsdtGrant) {
        require(grant.amount.signum() > 0) { "지급액은 0보다 커야 합니다." }
        if (!balances.lockCash(member)) throw loginRequired()
        val previous = jdbc.sql("SELECT amount_usdt FROM paper_grants WHERE member_id = ? AND grant_id = ?")
            .params(member, grant.id).query(BigDecimal::class.java).optional().orElse(null)
        if (previous != null) {
            require(previous.compareTo(grant.amount) == 0) { "같은 지급 번호에 다른 금액이 지정되었습니다." }
            return
        }
        val equity = portfolio.view(member).totalUsdt?.toBigDecimal()
            ?: throw QuoteUnavailable("지급 직전의 계좌를 평가할 호가가 필요합니다.")
        require(equity.signum() > 0) { "지급 직전 계좌 가치가 0입니다." }
        jdbc.sql("INSERT INTO paper_grants(member_id, grant_id, amount_usdt, equity_before_usdt) VALUES (?, ?, ?, ?)")
            .params(member, grant.id, grant.amount, equity).update()
    }
}
