package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.exchange.activeUsdtSymbols
import com.papertrading.exchange.streamGroups
import com.papertrading.exchange.archiveBar
import com.papertrading.exchange.epochMillis
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ExchangeParsingTest {
    @Test fun `active spot catalog keeps unicode USDT pairs and excludes other markets`() {
        val rows = listOf(
            listOf("牛来USDT", "USDT", "TRADING", true),
            listOf("BTCUSDT", "USDT", "TRADING", true),
            listOf("BTCUSDC", "USDC", "TRADING", true),
            listOf("OLDUSDT", "USDT", "BREAK", true),
            listOf("OFFUSDT", "USDT", "TRADING", false),
        ).map { mapOf("symbol" to it[0], "quoteAsset" to it[1], "status" to it[2], "isSpotTradingAllowed" to it[3]) }
        val exchange = jacksonObjectMapper().valueToTree<com.fasterxml.jackson.databind.JsonNode>(mapOf("symbols" to rows))
        assertThat(activeUsdtSymbols(exchange)).containsExactly("BTCUSDT", "牛来USDT")
    }

    @Test fun `all candle streams are covered once and only watched pairs receive depth and trades`() {
        val symbols = (1..526).map { "COIN${it}USDT" }
        val groups = streamGroups(symbols, listOf(symbols.last()))
        assertThat(groups.filterNot { it.detail }.flatMap { it.symbols }).isEqualTo(symbols)
        assertThat(groups.all { it.symbols.size <= 40 }).isTrue()
        val ticker = groups.single { "!miniTicker@arr" in it.url() }
        assertThat(ticker.url()).endsWith("streams=!miniTicker@arr").doesNotContain("kline")
        assertThat(groups.first()).isEqualTo(ticker)
        assertThat(groups.single { it.detail }.url()).contains("coin526usdt@depth20@100ms", "coin526usdt@trade")
    }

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
