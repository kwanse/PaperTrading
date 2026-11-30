package com.papertrading.storage

import com.papertrading.market.Bar
import com.papertrading.market.CandleQuery
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.HexFormat

data class CandleObjectKey(val symbol: String, val day: Long)

interface CandleObjectStorage {
    /** A successful PUT returns the SHA-256 of the bytes received at this key. */
    fun put(key: CandleObjectKey, bytes: ByteArray): String
    fun page(query: CandleQuery, cutoff: Long): List<Bar>
}

internal fun sha256(bytes: ByteArray): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

@Component
class MockCandleObjectStorage : CandleObjectStorage {
    override fun put(key: CandleObjectKey, bytes: ByteArray): String = sha256(bytes)

    override fun page(query: CandleQuery, cutoff: Long): List<Bar> {
        if (query.before <= cutoff) return emptyList()
        val interval = query.key.interval
        var time = interval.start(query.before - 1)
        val result = ArrayList<Bar>(query.limit)
        while (time >= cutoff && result.size < query.limit) {
            result += sample.copy(time = time, samples = interval.seconds)
            time -= interval.seconds * 1000
        }
        return result.asReversed()
    }

    private val sample = Bar(0, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
        BigDecimal.ZERO, BigDecimal.ZERO)
}
