package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.api.LiveCandleSeries
import com.papertrading.storage.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class LiveCandleSeriesTest {
    @TempDir lateinit var directory: Path
    private val monday = Instant.parse("2026-11-23T00:00:00Z").toEpochMilli()
    private val market = LiveMarket()
    private val key = CandleKey("BTCUSDT", QuoteCurrency.USDT, Interval.SECOND)
    private val state = market.symbol(key.symbol)

    private fun trade(id: Int, time: Long, price: Int) =
        Trade(id.toString(), price.toBigDecimal(), 1.toBigDecimal(), time, "BUY")

    private fun withSeries(time: Long, test: (LiveCandleSeries, CandleStore) -> Unit) {
        val props = MarketProperties(candlePath = directory.toString(), dailyArchive = false)
        val clock = Clock.fixed(Instant.ofEpochMilli(time), ZoneOffset.UTC)
        CandleStore(props, jacksonObjectMapper(), clock).use { store ->
            val history = CandleHistory(store, MockCandleObjectStorage(), props, clock)
            test(LiveCandleSeries(store, history, market, clock), store)
        }
    }

    @Test fun `overlapping trades keep the entire second after the trades list rolls over`() {
        state.seedTrade(trade(1, monday - 1000, 999), monday)
        for (id in 3..104) state.put(trade(id, monday + id, id))
        state.seedTrade(trade(2, monday + 2, 120), monday + 300)
        state.put(trade(3, monday + 3, 3))
        val ticks = state.candleTicks()
        assertThat(ticks.trades).hasSize(100)
        val bar = ticks.seconds.single()
        assertThat(bar.open).isEqualByComparingTo("120")
        assertThat(bar.high).isEqualByComparingTo("120")
        assertThat(bar.low).isEqualByComparingTo("3")
        assertThat(bar.close).isEqualByComparingTo("104")
        assertThat(bar.volume).isEqualByComparingTo("103")
        assertThat(bar.complete).isFalse()
    }

    @Test fun `every interval revises the same candle across ticks and replaces its finalized seconds`() {
        val second = monday + 901_000
        withSeries(second + 900) { series, store ->
            val old = trade(1, second - 1000, 15)
            val closed = Bar(second - 1000, old.price, old.price, old.price, old.price, old.quantity, old.price)
            store.disk.update { store.put(it, key, DiskCandle(closed)) }
            state.put(closed)
            state.put(trade(2, second + 20, 12))

            fun current(interval: Interval) = series.recent(key.copy(interval = interval), state.candleTicks().seconds,
                market.rate()).last()
            Interval.entries.forEach { assertThat(current(it).close).isEqualByComparingTo("12") }
            state.put(trade(3, second + 300, 18))
            state.put(trade(4, second + 700, 9))
            for (interval in Interval.entries) {
                val bar = current(interval)
                val isSecond = interval == Interval.SECOND
                assertThat(bar.time).isEqualTo(interval.start(second))
                assertThat(bar.open).isEqualByComparingTo(if (isSecond) "12" else "15")
                assertThat(bar.high).isEqualByComparingTo("18")
                assertThat(bar.low).isEqualByComparingTo("9")
                assertThat(bar.close).isEqualByComparingTo("9")
                assertThat(bar.volume).isEqualByComparingTo(if (isSecond) "3" else "4")
                assertThat(bar.quoteVolume).isEqualByComparingTo(if (isSecond) "39" else "54")
                assertThat(bar.complete).isFalse()
            }
            val confirmed = current(Interval.SECOND).copy(high = 20.toBigDecimal(), volume = 5.toBigDecimal(),
                quoteVolume = 65.toBigDecimal(), complete = true)
            state.put(confirmed)
            state.put(trade(5, second + 900, 99))
            assertThat(current(Interval.SECOND)).isEqualTo(confirmed)
            assertThat(current(Interval.HOUR).volume).isEqualByComparingTo("6")
            assertThat(current(Interval.HOUR).high).isEqualByComparingTo("20")
            assertThat(store.page(CandleQuery(key, second + 1000))).containsExactly(closed)
        }
    }

    @Test fun `first trade starts each new UTC interval before the previous close arrives`() {
        withSeries(monday + 500) { series, _ ->
            state.put(trade(1, monday - 10, 99))
            state.put(trade(2, monday + 10, 8))
            fun recent(interval: Interval) = series.recent(key.copy(interval = interval), state.candleTicks().seconds,
                market.rate())
            for (interval in Interval.entries) {
                val bars = recent(interval)
                assertThat(bars.map { it.time }).containsExactly(interval.start(monday - 10), monday)
                assertThat(bars.last().open).isEqualByComparingTo("8")
                assertThat(bars.last().high).isEqualByComparingTo("8")
            }
            val previous = recent(Interval.SECOND).first().copy(volume = 4.toBigDecimal(), complete = true)
            state.put(previous)
            for (interval in Interval.entries) {
                val bars = recent(interval)
                assertThat(bars.first().volume).isEqualByComparingTo("4")
                assertThat(bars.last().volume).isEqualByComparingTo("1")
            }
        }
    }

    @Test fun `live KRW close follows the quote while final seconds use their opening rate`() {
        withSeries(monday + 900) { series, _ ->
            market.startFxStream(monday - 1000)
            market.upbitConnected = true
            market.put(Rate(monday - 1000, 1000.toBigDecimal(), monday - 900))
            market.put(Rate(monday, 1100.toBigDecimal(), monday + 100))
            state.put(trade(1, monday + 200, 10))
            fun recent() = series.recent(key.copy(currency = QuoteCurrency.KRW, interval = Interval.HOUR),
                state.candleTicks().seconds, market.rate()).single()
            assertThat(recent().open).isEqualByComparingTo("10000")
            assertThat(recent().close).isEqualByComparingTo("11000")
            state.put(trade(2, monday + 300, 9))
            assertThat(recent().high).isEqualByComparingTo("11000")
            assertThat(recent().close).isEqualByComparingTo("9900")
            state.put(state.candleTicks().seconds.single().copy(complete = true))
            assertThat(recent().close).isEqualByComparingTo("9000")
        }
    }
}
