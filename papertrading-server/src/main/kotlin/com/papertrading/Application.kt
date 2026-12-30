package com.papertrading

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.scheduling.annotation.EnableScheduling
import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(MarketProperties::class)
class Application {
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun httpClient(): HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10)).build()
}

@ConfigurationProperties("market")
data class MarketProperties(
    val symbols: List<String> = listOf("ALL"),
    val enabled: Boolean = true,
    val previousCandleUrl: String = "",
    val previousCandleUser: String = "",
    val previousCandlePassword: String = "",
    val candlePath: String = "./var/candles",
    val journalPath: String = "./var/journal",
    val dailyArchive: Boolean = true,
    val packStorageUrl: String = "http://127.0.0.1:8081",
    val packStorageTokenFile: String = "",
    val archivePath: String = "./var/archives",
    val maxPendingRecords: Long = 100_000,
    val minFreeDiskBytes: Long = 2L * 1024 * 1024 * 1024,
    val allowedOrigins: List<String> = listOf("http://127.0.0.1:5173"),
) {
    init {
        require(symbols == listOf("ALL") || (symbols.isNotEmpty() && symbols.all(::isUsdtSymbol)))
        require(maxPendingRecords >= 10_000)
    }
}

private val usdtSymbol = Regex("""[\p{L}\p{M}\p{N}_-]+USDT""")

fun isUsdtSymbol(symbol: String) = usdtSymbol.matches(symbol)

fun main(args: Array<String>) {
    runApplication<Application>(*args)
}
