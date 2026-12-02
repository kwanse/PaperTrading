package com.papertrading.trading

import com.papertrading.member.requireMemberId
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class AccountController(private val balances: PaperBalances) {
    @GetMapping("/api/trading/balances")
    fun balances(request: HttpServletRequest) = balances.forMember(request.requireMemberId()).map(Balance::view)
}
