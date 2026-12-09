package com.papertrading.trading

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.ZoneOffset
import java.util.UUID

private data class FilledLevel(val position: Int, val price: BigDecimal, val quantity: BigDecimal,
    val fee: BigDecimal, val generation: Long, val cursor: BigDecimal, val used: BigDecimal)

@Repository
class OrderLedger(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {
    fun receipt(member: UUID, id: UUID): Receipt? =
        jdbc.sql("SELECT receipt FROM paper_orders WHERE member_id = ? AND request_id = ?")
            .params(member, id).query { row, _ -> mapper.readValue(row.getString(1), Receipt::class.java) }
            .optional().orElse(null)

    fun save(member: UUID, receipt: Receipt) {
        val payload = mapper.writeValueAsString(receipt)
        jdbc.sql("""
            INSERT INTO paper_orders(member_id, request_id, asset, side, quantity, filled, settled_at, receipt)
            VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
            ON CONFLICT(member_id, request_id) DO UPDATE SET quantity = excluded.quantity, filled = excluded.filled,
                settled_at = excluded.settled_at, receipt = excluded.receipt
        """.trimIndent()).params(member, receipt.requestId, receipt.asset, receipt.side.name,
            receipt.quantity.toBigDecimal(), receipt.filled, receipt.settledAt.atOffset(ZoneOffset.UTC), payload).update()
        jdbc.sql("""
            INSERT INTO paper_order_events(member_id, request_id, order_version, receipt) VALUES (?, ?, ?, CAST(? AS jsonb))
        """.trimIndent()).params(member, receipt.requestId, receipt.version, payload).update()
        // PostgreSQL delivers this wakeup only after the transaction commits, including to other SSE servers.
        jdbc.sql("SELECT pg_notify('paper_order_commits', ?)").param(member.toString()).query { _, _ -> true }.single()
    }

    internal fun used(member: UUID, pair: String, side: Side): Map<BigDecimal, UsedDepth> =
        jdbc.sql("SELECT * FROM paper_used_depth WHERE member_id = ? AND pair = ? AND side = ?")
            .params(member, pair, side.name).query { row, _ ->
                row.getBigDecimal("price").stripTrailingZeros() to UsedDepth(row.getObject("source_run", UUID::class.java),
                    row.getLong("generation"), row.getBigDecimal("cursor_quantity"), row.getBigDecimal("used_quantity"))
            }.list().toMap()

    internal fun recordFills(member: UUID, receipt: Receipt, plan: FillPlan) {
        val levels = plan.legs.mapIndexed { index, leg ->
            FilledLevel(index, leg.price, leg.quote.quantity, leg.quote.fee, leg.used.generation, leg.used.cursor, leg.used.used)
        }
        val rows = mapper.writeValueAsString(levels)
        val quote = plan.legs.first().quote
        jdbc.sql("""
            INSERT INTO paper_fills(member_id, request_id, order_version, level_index, executed_at, price,
                quantity, fee, fee_asset, usdt_krw)
            SELECT ?, ?, ?, position, ?, price, quantity, fee, ?, ?
            FROM jsonb_to_recordset(CAST(? AS jsonb)) AS f(position int, price numeric, quantity numeric, fee numeric)
        """.trimIndent()).params(member, receipt.requestId, receipt.version, receipt.settledAt.atOffset(ZoneOffset.UTC),
            quote.feeAsset, quote.fxBid, rows).update()
        // A price outside the visible book starts a new supply generation when it reappears.
        jdbc.sql("""
            DELETE FROM paper_used_depth WHERE member_id = :member AND pair = :pair AND side = :side
            AND price NOT IN (:visible)
        """.trimIndent()).param("member", member).param("pair", receipt.pair()).param("side", receipt.side.name)
            .param("visible", plan.visiblePrices).update()
        jdbc.sql("""
            INSERT INTO paper_used_depth(member_id, pair, side, price, source_run, generation, cursor_quantity, used_quantity)
            SELECT ?, ?, ?, price, ?, generation, cursor, used FROM jsonb_to_recordset(CAST(? AS jsonb))
                AS f(price numeric, generation bigint, cursor numeric, used numeric)
            ON CONFLICT(member_id, pair, side, price) DO UPDATE SET source_run = excluded.source_run,
                generation = excluded.generation, cursor_quantity = excluded.cursor_quantity, used_quantity = excluded.used_quantity
        """.trimIndent()).params(member, receipt.pair(), receipt.side.name, DepthLevel.run, rows).update()
    }

    fun history(member: UUID): List<Receipt> =
        jdbc.sql("SELECT receipt FROM paper_orders WHERE member_id = ? ORDER BY settled_at DESC, request_id")
            .param(member).query { row, _ -> mapper.readValue(row.getString(1), Receipt::class.java) }.list()
}
