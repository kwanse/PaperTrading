package com.papertrading.trading

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val ALL = "*"
enum class RankingBasis { REALIZED, TOTAL }
enum class RankingPeriod { LIFETIME, MONTH }
data class RankingScore(val member: UUID, val profit: String)
data class RankingRow(val rank: Int, val nickname: String, val profitKrw: String)
data class RankingView(val asOf: Instant?, val stale: Boolean, val rows: List<RankingRow>)

private data class Holding(val member: UUID, val balance: Balance)
private data class Scores(val at: Instant, val scores: List<RankingScore>)
private typealias Positions = Map<UUID, List<Balance>>

private fun List<Holding>.scopes(): Map<String, Positions> {
    val groups = groupBy { it.balance.asset } + (ALL to this)
    return groups.mapValues { (_, holdings) -> holdings.groupBy({ it.member }, { it.balance }) }
}

private fun ValuationBooks.scores(positions: Positions): Map<UUID, BigDecimal>? {
    val scores = mutableMapOf<UUID, BigDecimal>()
    for ((member, holdings) in positions) scores[member] = profit(holdings) ?: return null
    return scores
}

@Service
class InvestorRankings(
    private val jdbc: JdbcClient, private val feed: ValuationFeed, private val clock: Clock,
    private val mapper: ObjectMapper,
) {
    @Scheduled(fixedDelay = 5000)
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    fun refresh() {
        val now = clock.instant()
        val month = monthStart(now)
        val holdings = jdbc.sql("""
            SELECT member_id, asset, quantity, cost_krw, realized_krw FROM paper_balances WHERE asset <> 'KRW'
        """.trimIndent()).query { row, _ -> Holding(row.getObject(1, UUID::class.java), readBalance(row)) }.list()
        val boundary = month.atStartOfDay(SEOUL).toOffsetDateTime()
        val previous = jdbc.sql("""
            SELECT DISTINCT ON (member_id, asset) member_id, asset, quantity, cost_krw, realized_krw
            FROM paper_entries WHERE asset <> 'KRW' AND settled_at < ?
            ORDER BY member_id, asset, settled_at DESC, id DESC
        """.trimIndent()).param(boundary).query { row, _ ->
            Holding(row.getObject(1, UUID::class.java), readBalance(row))
        }.list().scopes()
        val books = feed.capture(holdings.map { it.balance.asset }.toSet(), now)
        val opening = feed.opening(month)
        for ((scope, members) in holdings.scopes()) {
            val current = books.scores(members) ?: continue
            save(scope, "lifetime", now, current)
            val baseline = opening.scores(previous[scope].orEmpty()) ?: continue
            save(scope, month.toString(), now, current.mapValues { (member, score) -> score - (baseline[member] ?: ZERO) })
        }
    }

    private fun save(scope: String, period: String, at: Instant, scores: Map<UUID, BigDecimal>) {
        val values = scores.map { (member, profit) -> RankingScore(member, profit.decimalText()) }
        jdbc.sql("""
            INSERT INTO paper_rankings VALUES (?, ?, ?, CAST(? AS jsonb))
            ON CONFLICT (scope, period) DO UPDATE SET valued_at = excluded.valued_at, scores = excluded.scores
            WHERE paper_rankings.valued_at < excluded.valued_at
        """.trimIndent()).params(scope, period, at.atOffset(ZoneOffset.UTC), mapper.writeValueAsString(values)).update()
    }

    fun assets(): List<String> =
        jdbc.sql("SELECT DISTINCT asset FROM paper_balances WHERE asset <> 'KRW' ORDER BY asset")
            .query(String::class.java).list()

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun view(scope: String, period: RankingPeriod, basis: RankingBasis): RankingView {
        val now = clock.instant()
        val month = monthStart(now)
        val from = if (period == RankingPeriod.MONTH) month.atStartOfDay(SEOUL).toOffsetDateTime()
            else Instant.EPOCH.atOffset(ZoneOffset.UTC)
        val scores = if (basis == RankingBasis.REALIZED) Scores(now, realized(scope, from)) else
            saved(scope, if (period == RankingPeriod.MONTH) month.toString() else "lifetime")
                ?: return RankingView(null, true, emptyList())
        val names = jdbc.sql("SELECT member_id, nickname FROM members")
            .query { row, _ -> row.getObject(1, UUID::class.java) to row.getString(2) }.list().toMap()
        val ranked = scores.scores.filter { it.member in names }
            .sortedWith(compareByDescending<RankingScore> { it.profit.toBigDecimal() }.thenBy { it.member })
        var rank = 0
        val rows = ranked.mapIndexed { index, entry ->
            if (index == 0 || ranked[index - 1].profit != entry.profit) rank = index + 1
            RankingRow(rank, names.getValue(entry.member), entry.profit)
        }
        return RankingView(scores.at, now.toEpochMilli() - scores.at.toEpochMilli() > QUOTE_LIFETIME_MS, rows)
    }

    private fun realized(scope: String, from: OffsetDateTime): List<RankingScore> =
        jdbc.sql("""
            SELECT e.member_id, sum(e.realized_change) AS profit FROM paper_entries e
            JOIN paper_orders o USING (member_id, request_id)
            WHERE e.disposal AND e.settled_at >= ? AND (? = '*' OR e.asset = ?)
            GROUP BY e.member_id HAVING bool_or(o.side = 'SELL' OR ? = 'USDT')
        """.trimIndent()).params(from, scope, scope, scope)
            .query { row, _ -> RankingScore(row.getObject(1, UUID::class.java), row.getBigDecimal(2).decimalText()) }.list()

    private fun saved(scope: String, period: String): Scores? =
        jdbc.sql("SELECT valued_at, scores FROM paper_rankings WHERE scope = ? AND period = ?")
            .params(scope, period).query { row, _ ->
                Scores(row.getTimestamp(1).toInstant(), mapper.readValue(row.getString(2)))
            }.optional().orElse(null)
}
