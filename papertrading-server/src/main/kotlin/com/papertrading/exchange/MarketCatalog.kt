package com.papertrading.exchange

import com.papertrading.MarketProperties
import com.papertrading.storage.CandleStore
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

@Component
class MarketCatalog(
    private val properties: MarketProperties,
    private val rest: ExchangeRest,
    private val store: CandleStore,
    private val clock: Clock,
) {
    private val automatic = properties.symbols == listOf("ALL")
    private val logger = LoggerFactory.getLogger(javaClass)
    private val catalogKey = "binance:spot:usdt"
    @Volatile final var symbols: List<String> = if (automatic) {
        store.metadata(catalogKey)?.split(',').orEmpty()
    } else properties.symbols.distinct().sorted()
        private set
    @Volatile final var wonNames = mapOf("KRW-USDT" to "테더")
        private set

    @Scheduled(fixedDelay = 60000) fun refreshWonMarkets() {
        if (!properties.enabled) return
        try {
            val names = rest.wonMarkets()
            if (names.isNotEmpty()) wonNames = names
        } catch (failure: Exception) {
            logger.warn("업비트 원화 마켓 목록 조회 실패", failure)
        }
    }

    private var nextRefresh = 0L

    @Scheduled(fixedDelay = 10000) fun refresh() {
        if (!automatic || !properties.enabled || clock.millis() < nextRefresh) return
        try {
            val active = rest.activeSymbols()
            if (active != symbols) {
                store.saveMetadata(catalogKey, active.joinToString(","))
                symbols = active
                logger.info("바이낸스 USDT 현물 수집 목록 갱신: {}종목", active.size)
            }
            nextRefresh = clock.millis() + Duration.ofMinutes(10).toMillis()
        } catch (failure: Exception) {
            logger.warn("USDT 현물 목록 갱신 실패, 마지막 목록을 유지합니다", failure)
        }
    }

    fun contains(symbol: String) = symbols.binarySearch(symbol) >= 0

    fun nextSymbol(job: String): String? {
        val active = symbols
        if (active.isEmpty()) return null
        val key = "rotation:$job"
        val previous = store.metadata(key)
        val position = previous?.let { active.binarySearch(it) }
        val index = when {
            position == null -> 0
            position < 0 -> -position - 1
            else -> position + 1
        }
        val next = active[index % active.size]
        store.saveMetadata(key, next)
        return next
    }
}
