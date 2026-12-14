package com.papertrading.trading

import com.papertrading.member.requireMemberId
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

data class RankingPage(val asOf: Instant?, val stale: Boolean, val totalRows: Int, val rows: List<RankingRow>)

@RestController
class PortfolioController(private val portfolio: PaperPortfolio, private val rankings: InvestorRankings) {
    @GetMapping("/api/trading/portfolio")
    fun portfolio(request: HttpServletRequest) = portfolio.view(request.requireMemberId())

    @GetMapping("/api/trading/ranking-assets")
    fun assets() = rankings.assets()

    @GetMapping("/api/trading/rankings")
    fun rankings(
        @RequestParam(defaultValue = "*") scope: String,
        @RequestParam(defaultValue = "PROFIT") metric: RankingMetric,
        @RequestParam(defaultValue = "TOTAL") basis: RankingBasis,
        @RequestParam(defaultValue = "0") offset: Int,
        @RequestParam(defaultValue = "50") limit: Int,
    ): RankingPage {
        require(offset >= 0 && limit in 1..100) { "순위 범위를 확인하세요." }
        val board = rankings.view(scope, basis, metric)
        val start = minOf(offset, board.rows.size)
        val end = start + minOf(limit, board.rows.size - start)
        return RankingPage(board.asOf, board.stale, board.rows.size, board.rows.subList(start, end))
    }
}
