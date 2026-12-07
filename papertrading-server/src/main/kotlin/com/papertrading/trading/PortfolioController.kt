package com.papertrading.trading

import com.papertrading.member.requireMemberId
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
class PortfolioController(private val portfolio: PaperPortfolio, private val rankings: InvestorRankings) {
    @GetMapping("/api/trading/portfolio")
    fun portfolio(request: HttpServletRequest) = portfolio.view(request.requireMemberId())

    @GetMapping("/api/trading/ranking-assets")
    fun assets() = rankings.assets()

    @GetMapping("/api/trading/rankings")
    fun rankings(
        @RequestParam(defaultValue = "*") scope: String,
        @RequestParam(defaultValue = "LIFETIME") period: RankingPeriod,
        @RequestParam(defaultValue = "TOTAL") basis: RankingBasis,
    ) = rankings.view(scope, period, basis)
}
