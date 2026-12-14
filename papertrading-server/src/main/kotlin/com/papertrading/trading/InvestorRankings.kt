package com.papertrading.trading

import com.papertrading.exchange.MarketCatalog
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.UUID

enum class RankingBasis { REALIZED, TOTAL }
enum class RankingMetric { PROFIT, RETURN }
data class RankingRow(val rank: Int, val nickname: String, val profitUsdt: String, val returnPct: String?)
data class RankingView(val asOf: Instant?, val stale: Boolean, val rows: List<RankingRow>)

private data class Investor(val id: UUID, val nickname: String)
private data class Holding(val investor: Investor, val balance: Balance)
private data class RankingRate(val profit: BigDecimal, val capital: BigDecimal) : Comparable<RankingRate> {
    override fun compareTo(other: RankingRate) = (profit * other.capital).compareTo(other.profit * capital)
    fun display() = percent(profit, capital)?.decimalText()
}

private fun rate(profit: BigDecimal?, capital: BigDecimal): RankingRate? =
    profit?.takeIf { capital.signum() > 0 }?.let { RankingRate(it, capital) }

private data class Score(val investor: Investor, val profit: BigDecimal, val rate: RankingRate?)
private data class Board(val at: Instant, val scores: List<Score>, val rows: Map<RankingMetric, List<RankingRow>>)
private data class BoardKey(val asset: String, val basis: RankingBasis)
private data class Snapshot(val at: Instant?, val boards: Map<BoardKey, Board>)

private fun sortedRows(scores: List<Score>, metric: RankingMetric): List<RankingRow> {
    val byScore = when (metric) {
        RankingMetric.PROFIT -> compareByDescending<Score> { it.profit }
        RankingMetric.RETURN -> compareByDescending<Score> { it.rate }
    }
    val eligible = if (metric == RankingMetric.RETURN) scores.filter { it.rate != null } else scores
    val sorted = eligible.sortedWith(byScore.thenBy { it.investor.id })
    var rank = 0
    return sorted.mapIndexed { index, score ->
        if (index == 0 || byScore.compare(score, sorted[index - 1]) != 0) rank = index + 1
        RankingRow(rank, score.investor.nickname, score.profit.decimalText(), score.rate?.display())
    }
}

private class Scores {
    val realized = mutableListOf<Score>()
    val total = mutableListOf<Score>()
    var complete = true

    fun add(investor: Investor, profit: BigDecimal?, totalRate: RankingRate?, realizedProfit: BigDecimal, sold: BigDecimal) {
        if (profit == null) complete = false else total.add(Score(investor, profit, totalRate))
        if (sold.signum() > 0) realized.add(Score(investor, realizedProfit, rate(realizedProfit, sold)))
    }
}

@Service
class InvestorRankings(
    private val jdbc: JdbcClient, private val feed: ValuationFeed, private val clock: Clock,
    private val catalog: MarketCatalog,
) {
    @Volatile private var published = Snapshot(null, emptyMap())

    @Scheduled(fixedRate = 3000)
    @Synchronized
    fun refresh() {
        // One statement gives balances, funding and names the same PostgreSQL snapshot.
        val holdings = jdbc.sql("""
            SELECT b.*, m.nickname FROM paper_balances b JOIN members m USING (member_id)
            ORDER BY b.member_id, b.asset
        """.trimIndent()).query { row, _ ->
            Holding(Investor(row.getObject("member_id", UUID::class.java), row.getString("nickname")), readBalance(row))
        }.list()
        val assets = holdings.map { it.balance }.filter { it.asset != "USDT" && it.quantity.signum() > 0 }
            .mapTo(mutableSetOf()) { it.asset }
        feed.subscribe(assets)
        val now = clock.instant()
        publish(holdings, feed.capture(assets, now), now)
    }

    private fun scores(holdings: List<Holding>, books: ValuationBooks): Map<String, Scores> {
        val scopes = mutableMapOf("*" to Scores())
        for ((investor, entries) in holdings.groupBy { it.investor }) {
            val cash = entries.single { it.balance.asset == "USDT" }.balance
            var profit: BigDecimal? = ZERO
            var realized = ZERO
            var sold = ZERO
            for ((_, coin) in entries) {
                if (coin.asset == "USDT") continue
                val gain = books.value(coin)?.let { it - coin.costUsdt + coin.realizedUsdt }
                profit = gain?.let { profit?.plus(it) }
                realized += coin.realizedUsdt
                sold += coin.soldCostUsdt
                scopes.getOrPut(coin.asset, ::Scores).add(investor, gain, rate(gain, coin.costUsdt + coin.soldCostUsdt),
                    coin.realizedUsdt, coin.soldCostUsdt)
            }
            val equity = profit?.plus(cash.costUsdt)
            scopes.getValue("*").add(investor, profit, rate(equity?.minus(cash.fundUnits), cash.fundUnits), realized, sold)
        }
        return scopes
    }

    private fun publish(holdings: List<Holding>, books: ValuationBooks, at: Instant) {
        val scopes = scores(holdings, books)
        val previous = published.boards
        val next = mutableMapOf<BoardKey, Board>()
        for ((asset, scores) in scopes) {
            for (basis in RankingBasis.entries) {
                val key = BoardKey(asset, basis)
                val old = previous[key]
                if (basis == RankingBasis.TOTAL && !scores.complete) {
                    if (old != null) next[key] = old
                    continue
                }
                val list = if (basis == RankingBasis.TOTAL) scores.total else scores.realized
                next[key] = if (old != null && old.scores == list) old.copy(at = at)
                    else Board(at, list, RankingMetric.entries.associateWith { sortedRows(list, it) })
            }
        }
        // Readers retain the complete previous generation until this single publication.
        published = Snapshot(at, next)
    }

    fun assets(): List<String> = catalog.symbols.map { it.removeSuffix("USDT") }

    fun view(scope: String, basis: RankingBasis, metric: RankingMetric): RankingView {
        val snapshot = published
        val board = snapshot.boards[BoardKey(scope, basis)]
        val unavailable = board == null && basis == RankingBasis.TOTAL &&
            snapshot.boards.containsKey(BoardKey(scope, RankingBasis.REALIZED))
        val at = board?.at ?: snapshot.at.takeUnless { unavailable }
        val stale = at == null || at != snapshot.at || clock.millis() - at.toEpochMilli() > QUOTE_LIFETIME_MS
        return RankingView(at, stale, board?.rows?.get(metric).orEmpty())
    }
}
