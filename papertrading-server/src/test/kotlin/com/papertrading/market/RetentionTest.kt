package com.papertrading.market

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class RetentionTest {
    @Test fun `USDT uses five calendar years and KRW exactly thirty days`() {
        val now = Instant.parse("2024-02-29T12:00:00Z")
        assertThat(historyCutoff(QuoteCurrency.USDT, now))
            .isEqualTo(Instant.parse("2019-02-28T12:00:00Z").toEpochMilli())
        assertThat(historyCutoff(QuoteCurrency.KRW, now))
            .isEqualTo(Instant.parse("2024-01-30T12:00:00Z").toEpochMilli())
    }

    @Test fun `weekly bucket crossing won retention boundary is excluded by its start`() {
        val now = Instant.parse("2026-11-22T12:00:00Z")
        val cutoff = historyCutoff(QuoteCurrency.KRW, now)
        assertThat(Interval.WEEK.start(cutoff)).isLessThan(cutoff)
    }
}
