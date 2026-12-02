package com.papertrading.api

import com.papertrading.market.*
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/markets")
class MarketController(private val queries: MarketQueries) {
    @GetMapping fun overview(@RequestParam(defaultValue = "USDT") currency: QuoteCurrency) = queries.overview(currency)

    @GetMapping("/symbols") fun symbols() = queries.symbols()

    @GetMapping("/{symbol}/candles") fun candles(
        @PathVariable symbol: String,
        @RequestParam(defaultValue = "USDT") currency: QuoteCurrency,
        @RequestParam(defaultValue = "1H") interval: String,
        @RequestParam(defaultValue = "9223372036854775807") before: Long,
        @RequestParam(defaultValue = "300") limit: Int,
    ): CandlePage = queries.candles(CandleQuery(CandleKey(symbol, currency, Interval.parse(interval)), before, limit))
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun badRequest(error: IllegalArgumentException) = mapOf("message" to error.message)
}
