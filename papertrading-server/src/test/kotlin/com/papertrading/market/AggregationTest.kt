package com.papertrading.market

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

class AggregationTest {
    private fun bar(second: Int) = Bar(
        second * 1000L, 10.toBigDecimal(), 12.toBigDecimal(), 9.toBigDecimal(),
        11.toBigDecimal(), BigDecimal.ONE, 11.toBigDecimal(),
    )

    @Test fun `aggregation is absolute and independent of input order`() {
        val bars = (0 until 900).map(::bar)
        val result = aggregate(bars.reversed(), Interval.FIFTEEN_MINUTES)!!
        assertThat(result.volume).isEqualByComparingTo("900")
        assertThat(result.complete).isTrue()
        assertThat(aggregate(bars, Interval.FIFTEEN_MINUTES)).isEqualTo(result)
    }

    @Test fun `duplicates are rejected instead of inflating volume`() {
        assertThatThrownBy { aggregate(listOf(bar(0), bar(0)), Interval.FIFTEEN_MINUTES) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `missing seconds produce an explicitly incomplete candle`() {
        val result = aggregate((1 until 900).map(::bar), Interval.FIFTEEN_MINUTES)!!
        assertThat(result.complete).isFalse()
        assertThat(result.samples).isEqualTo(899)
    }

    @Test fun `weekly buckets start on Monday UTC`() {
        val sunday = Instant.parse("2026-11-22T23:59:59Z").toEpochMilli()
        assertThat(Interval.WEEK.start(sunday))
            .isEqualTo(Instant.parse("2026-11-16T00:00:00Z").toEpochMilli())
    }

    @Test fun `convert seconds before aggregation and preserve base volume`() {
        val first = bar(0).convert(1400.toBigDecimal())
        val second = bar(1).convert(1500.toBigDecimal())
        val result = aggregate(listOf(first, second), Interval.FIFTEEN_MINUTES)!!
        assertThat(result.open).isEqualByComparingTo("14000")
        assertThat(result.close).isEqualByComparingTo("16500")
        assertThat(result.high).isEqualByComparingTo("18000")
        assertThat(result.volume).isEqualByComparingTo("2")
    }
}
