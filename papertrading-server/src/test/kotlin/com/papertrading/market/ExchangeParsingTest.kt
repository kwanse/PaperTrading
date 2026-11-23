package com.papertrading.market

import com.papertrading.exchange.archiveBar
import com.papertrading.exchange.epochMillis
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ExchangeParsingTest {
    @Test fun `archive microseconds and REST milliseconds map to the same candle key`() {
        assertThat(epochMillis(1735689600000000)).isEqualTo(1735689600000)
        assertThat(epochMillis(1735689600000)).isEqualTo(1735689600000)
    }

    @Test fun `CSV parsing keeps exact decimal prices and base volume`() {
        val bar = archiveBar("1735689600000000,0.12345678,0.13,0.12,0.125,10.5,1735689600999999,1.3125")!!
        assertThat(bar.open).isEqualByComparingTo("0.12345678")
        assertThat(bar.volume).isEqualByComparingTo("10.5")
        assertThat(bar.quoteVolume).isEqualByComparingTo("1.3125")
    }

    @Test fun `invalid price ranges fail instead of importing corrupted data`() {
        assertThatThrownBy {
            archiveBar("1735689600000000,100,90,80,100,10,1735689600999999,1000")
        }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `reconnect clears the old FX rate before accepting a new snapshot`() {
        val market = LiveMarket()
        market.upbitConnected = true
        market.put(Rate(1000, 1400.toBigDecimal(), 1100))
        market.startFxStream(10000)
        assertThat(market.rate()).isNull()
        assertThat(market.rateBefore(11000)).isNull()
        market.put(Rate(10000, 1500.toBigDecimal(), 10500))
        market.upbitConnected = true
        assertThat(market.rateBefore(10000)).isNull()
        assertThat(market.rateBefore(11000)).isEqualByComparingTo("1500")
    }
}
