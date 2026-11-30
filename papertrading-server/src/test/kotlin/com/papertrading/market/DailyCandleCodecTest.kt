package com.papertrading.market

import com.papertrading.storage.DailyCandleCodec
import com.papertrading.storage.MockCandleObjectStorage
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

class DailyCandleCodecTest {
    private val day = Instant.parse("2026-11-22T00:00:00Z").toEpochMilli()

    @Test fun `zstd round trip preserves signed deltas gaps and arbitrary decimal precision`() {
        val price = "999999999999999999999.12345678901234567890".toBigDecimal()
        val unit = "0.00000000000000000001".toBigDecimal()
        val first = Bar(day, price, price + unit, price - unit, price + unit, unit, price, 1, true)
        val second = first.copy(time = day + 86_399_000, open = price - unit, close = price, complete = false)
        val bytes = DailyCandleCodec.encode(day, sequenceOf(first, second))
        assertThat(bytes.take(4).map { it.toInt() and 255 }).containsExactly(0x28, 0xb5, 0x2f, 0xfd)
        val decoded = mutableListOf<Bar>()
        DailyCandleCodec.decode(day, bytes, decoded::add)
        assertThat(decoded).containsExactly(first, second)
        assertThatThrownBy { DailyCandleCodec.decode(day, bytes.copyOf(bytes.size - 1)) {} }
            .isInstanceOf(Exception::class.java)
        assertThatThrownBy { DailyCandleCodec.encode(day, sequenceOf(second, first)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `fixture respects exclusive cursor weekly alignment cutoff and page bound`() {
        val key = CandleKey("BTCUSDT", QuoteCurrency.KRW, Interval.WEEK)
        val week = Interval.WEEK.start(day)
        val query = CandleQuery(key, week + 1, 2)
        val cutoff = week - Interval.WEEK.seconds * 1000 + 1
        val storage = MockCandleObjectStorage()
        assertThat(storage.page(query, cutoff).map { it.time }).containsExactly(week)
        assertThat(storage.page(query.copy(before = week), cutoff)).isEmpty()
    }
}
