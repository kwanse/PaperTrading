package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.api.LiveCandleSeries
import com.papertrading.storage.*
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class PackCandleHistoryTest {
    @TempDir lateinit var directory: Path
    private val monday = Instant.parse("2026-11-23T00:00:00Z").toEpochMilli()
    private val today = monday + DAY_MILLIS
    private val clock = Clock.fixed(Instant.ofEpochMilli(today + 4 * 3_600_000), ZoneOffset.UTC)
    private val key = CandleKey("牛来USDT", QuoteCurrency.USDT, Interval.SECOND)

    @Test fun `published packs and pending local aggregates preserve gaps and week boundaries after restart`() {
        val blocks = mutableMapOf<String, ByteArray>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/blocks/0") { exchange -> serve(exchange, blocks) }
        server.start()
        val props = MarketProperties(candlePath = directory.toString(),
            packStorageUrl = "http://127.0.0.1:${server.address.port}")
        val storage = PackCandleObjectStorage(props, HttpClient.newHttpClient())
        val observation = bar(today + 3_600_000, 42)
        val lastMonday = bar(today - 1000, 11)
        val firstMonday = bar(monday, 1)
        try {
            val oldClock = Clock.fixed(Instant.ofEpochMilli(monday), ZoneOffset.UTC)
            CandleStore(props, jacksonObjectMapper(), oldClock).use { store ->
                val writer = BatchWriter(store, clock, props)
                for (bar in listOf(firstMonday, lastMonday, observation)) {
                    val record = JournalRecord(RecordKind.CANDLE, key.symbol, bar, Source.REST, 1)
                    writer.commit(UUID.randomUUID(), listOf(JournalEntry(1, record)))
                }
                DailyCandleArchive(store, storage, props, clock) {}.run(today) {}
            }
            CandleStore(props, jacksonObjectMapper(), clock).use { store ->
                val history = CandleHistory(store, storage, props, clock)
                val query = CandleQuery(key, clock.millis() + 1)
                assertThat(history.page(query)).containsExactly(firstMonday, lastMonday, observation)
                assertThat(history.page(query.copy(before = today, limit = 1))).containsExactly(lastMonday)
                val hourly = history.page(query.copy(key = key.copy(interval = Interval.HOUR)))
                assertThat(hourly.map { it.time }).containsExactly(monday, today - 3_600_000, observation.time)
                val week = history.page(query.copy(key = key.copy(interval = Interval.WEEK))).single()
                assertThat(week.time).isEqualTo(monday)
                assertThat(week.close).isEqualByComparingTo("42")
                assertThat(week.samples).isEqualTo(3)
                assertThat(week.complete).isFalse()
                assertThat(history.page(query.copy(key = key.copy(currency = QuoteCurrency.KRW)))).isEmpty()

                val series = LiveCandleSeries(history, LiveMarket(), clock)
                val tick = bar(clock.millis(), 47).copy(complete = false)
                val current = series.recent(key.copy(interval = Interval.WEEK), listOf(tick), null).single()
                assertThat(current.open).isEqualByComparingTo("1")
                assertThat(current.close).isEqualByComparingTo("47")
                assertThat(current.samples).isEqualTo(4)

                blocks.clear()
                assertThat(history.page(query)).containsExactly(observation)
                server.stop(0)
                assertThat(history.page(query)).containsExactly(observation)
                val disconnected = CandleHistory(store, storage, props, clock)
                val liveWeek = LiveCandleSeries(disconnected, LiveMarket(), clock)
                    .recent(key.copy(interval = Interval.WEEK), listOf(tick), null).single()
                assertThat(liveWeek.open).isEqualByComparingTo("42")
                assertThat(liveWeek.close).isEqualByComparingTo("47")
            }
        } finally {
            server.stop(0)
        }
    }

    @Test fun `empty disk and archive start the chart at the first current candle and leave gaps`() {
        val props = MarketProperties(candlePath = directory.toString())
        CandleStore(props, jacksonObjectMapper(), clock).use { store ->
            val history = CandleHistory(store, MemoryCandlePacks(), props, clock)
            val series = LiveCandleSeries(history, LiveMarket(), clock)
            val old = bar(today - 1000, 1)
            val current = bar(clock.millis(), 27).copy(complete = false)
            val following = bar(current.time + 2000, 29).copy(complete = false)
            for (interval in Interval.entries) {
                val selection = key.copy(interval = interval)
                assertThat(series.recent(selection, listOf(old), null)).isEmpty()
                val only = series.recent(selection, listOf(old, current), null).single()
                assertThat(only.time).isEqualTo(interval.start(current.time))
                assertThat(only.close).isEqualByComparingTo("27")
            }
            assertThat(series.recent(key, listOf(current, following), null)).containsExactly(current, following)
        }
    }

    private fun serve(exchange: HttpExchange, blocks: MutableMap<String, ByteArray>) = exchange.use {
        val key = it.requestURI.rawQuery
        when (it.requestMethod) {
            "PUT" -> {
                val bytes = it.requestBody.readBytes()
                val previous = blocks.putIfAbsent(key, bytes)
                val status = when {
                    previous == null -> 201
                    previous.contentEquals(bytes) -> 204
                    else -> 409
                }
                it.sendResponseHeaders(status, -1)
            }
            "GET" -> {
                val bytes = blocks[key]
                if (bytes == null) it.sendResponseHeaders(404, -1)
                else {
                    it.sendResponseHeaders(200, bytes.size.toLong())
                    it.responseBody.write(bytes)
                }
            }
        }
    }

    private fun bar(time: Long, price: Int): Bar {
        val value = price.toBigDecimal()
        return Bar(time, value, value, value, value, value, value)
    }
}
