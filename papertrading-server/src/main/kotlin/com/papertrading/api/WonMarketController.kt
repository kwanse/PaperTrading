package com.papertrading.api

import com.github.benmanes.caffeine.cache.Caffeine
import com.papertrading.exchange.ExchangeRest
import com.papertrading.exchange.MarketCatalog
import com.papertrading.market.Interval
import com.papertrading.market.LiveMarket
import com.papertrading.market.Ticker
import org.springframework.web.bind.annotation.*
import java.time.Duration

data class WonPair(val symbol: String, val name: String, val ticker: Ticker?)
private data class CandleRequest(val pair: String, val interval: Interval, val before: Long?, val limit: Int)

@RestController
@RequestMapping("/api/won-markets")
class WonMarketController(private val catalog: MarketCatalog, private val live: LiveMarket, private val rest: ExchangeRest) {
    private val pages = Caffeine.newBuilder().maximumSize(512).expireAfterWrite(Duration.ofSeconds(3))
        .build<CandleRequest, CandlePage>()

    @GetMapping fun markets() = catalog.wonNames.map { (symbol, name) -> WonPair(symbol, name, live.symbol(symbol).ticker()) }

    @GetMapping("/{pair}/candles")
    fun candles(@PathVariable pair: String, @RequestParam interval: String, @RequestParam before: Long?,
                @RequestParam(defaultValue = "200") limit: Int): CandlePage {
        require(pair in catalog.wonNames && limit in 1..300 && (before == null || before > 0))
        val key = CandleRequest(pair, Interval.parse(interval), before, minOf(200, limit))
        return pages.get(key) {
            val bars = rest.wonCandles(pair, key.interval, before, key.limit)
            CandlePage(bars, bars.firstOrNull()?.time?.takeIf { bars.size == key.limit }, 0)
        }
    }
}
