package com.papertrading.exchange

import com.papertrading.MarketProperties
import com.papertrading.market.*
import com.papertrading.storage.CandleStore
import com.papertrading.storage.Journals
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.*
import java.util.HexFormat
import java.util.zip.ZipInputStream

@Component
@ConditionalOnProperty(
    name = ["market.daily-archive"], havingValue = "false",
)
class ArchiveRecovery(
    private val properties: MarketProperties,
    private val client: HttpClient,
    private val rest: ExchangeRest,
    private val store: CandleStore,
    private val journals: Journals,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private var symbolIndex = 0
    @Volatile final var error: String? = null
        private set

    @Scheduled(fixedDelay = 5000, initialDelay = 10000) fun recover() {
        if (!properties.enabled || journals.history.pending() > properties.maxPendingRecords / 2) return
        try {
            store.assertOwnership()
            val symbol = properties.symbols[Math.floorMod(symbolIndex++, properties.symbols.size)]
            val earliest = earliest(symbol) ?: return
            recoverDailyTail(symbol, earliest)
            recoverMonth(symbol, earliest)
            error = null
        } catch (failure: Exception) {
            error = failure.message
            logger.warn("아카이브 복구 실패; 완료 체크포인트를 유지합니다", failure)
        }
    }

    private fun earliest(symbol: String): Long? {
        val key = "listing:$symbol"
        store.cursor(key)?.let { return it }
        val cutoff = historyCutoff(QuoteCurrency.USDT, clock.instant()) / 1000 * 1000
        val first = rest.candles(symbol, cutoff..clock.millis(), 1).firstOrNull() ?: return null
        checkpoint(Coverage(key, first.time, first.time, first.time))
        return first.time
    }

    private fun recoverDailyTail(symbol: String, earliest: Long) {
        val today = LocalDate.now(clock)
        var date = today.minusDays(1)
        while (YearMonth.from(date) == YearMonth.from(today) && millis(date.plusDays(1)) > earliest) {
            val key = "daily:$symbol:$date"
            if (store.cursor(key) == null) {
                importArchive(symbol, Archive("daily", date.toString(), key, millis(date), millis(date.plusDays(1))))
                return
            }
            date = date.minusDays(1)
        }
    }

    private fun recoverMonth(symbol: String, earliest: Long) {
        val key = "monthly:$symbol"
        val cursor = store.cursor(key)
        val month = if (cursor == null) YearMonth.now(clock).minusMonths(1)
            else YearMonth.from(Instant.ofEpochMilli(cursor).atZone(ZoneOffset.UTC)).minusMonths(1)
        val start = millis(month.atDay(1))
        val end = millis(month.plusMonths(1).atDay(1))
        if (end <= maxOf(earliest, historyCutoff(QuoteCurrency.USDT, clock.instant()))) return
        if (importArchive(symbol, Archive("monthly", month.toString(), key, start, end))) return
        // Missing monthly files never count as recovered. Try daily files for that
        // month, including the listing month, before advancing the monthly cursor.
        var date = month.atEndOfMonth()
        while (YearMonth.from(date) == month && millis(date.plusDays(1)) > earliest) {
            val dailyKey = "daily:$symbol:$date"
            if (store.cursor(dailyKey) == null) {
                importArchive(symbol, Archive("daily", date.toString(), dailyKey,
                    millis(date), millis(date.plusDays(1))))
                return
            }
            date = date.minusDays(1)
        }
        checkpoint(Coverage(key, start, end, start))
    }

    private fun importArchive(symbol: String, archive: Archive): Boolean {
        val fileName = "$symbol-1s-${archive.date}.zip"
        val url = "https://data.binance.vision/data/spot/${archive.period}/klines/$symbol/1s/$fileName"
        val expected = checksum(url) ?: return false
        val directory = Path.of(properties.archivePath)
        Files.createDirectories(directory)
        check(Files.getFileStore(directory).usableSpace > properties.minFreeDiskBytes + 1024L * 1024 * 1024) {
            "아카이브를 내려받을 디스크 공간이 부족합니다"
        }
        val file = Files.createTempFile(directory, "market-", ".zip")
        try {
            download(url, file)
            check(digest(file) == expected) { "아카이브 SHA-256 검증 실패: $fileName" }
            importRows(file, symbol)
            checkpoint(Coverage(archive.key, archive.start, archive.end, archive.start))
            return true
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun checksum(url: String): String? {
        val response = client.send(request("$url.CHECKSUM"), HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 404) return null
        check(response.statusCode() == 200) { "아카이브 체크섬 HTTP ${response.statusCode()}" }
        val hash = response.body().trim().split(Regex("\\s+")).first().lowercase()
        require(hash.matches(Regex("[a-f0-9]{64}")))
        return hash
    }

    private fun download(url: String, file: Path) {
        val response = client.send(request(url), HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { input ->
            check(response.statusCode() == 200) { "아카이브 다운로드 HTTP ${response.statusCode()}" }
            Files.newOutputStream(file).use { output -> input.copyTo(output) }
        }
    }

    private fun digest(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(65536)
            var count = input.read(buffer)
            while (count != -1) {
                digest.update(buffer, 0, count)
                count = input.read(buffer)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun importRows(file: Path, symbol: String) {
        val cutoff = historyCutoff(QuoteCurrency.USDT, clock.instant())
        val pending = ArrayList<JournalRecord>(5000)
        ZipInputStream(Files.newInputStream(file)).use { zip ->
            val entry = zip.nextEntry
            check(entry != null && !entry.isDirectory && entry.name.endsWith(".csv"))
            zip.bufferedReader().lineSequence().filter { it.isNotBlank() }.forEach { line ->
                val bar = archiveBar(line)
                if (bar != null && bar.time >= cutoff) pending += JournalRecord(
                    RecordKind.CANDLE, symbol, bar, Source.ARCHIVE, revision = 1,
                )
                if (pending.size == 5000) drain(pending)
            }
            drain(pending)
        }
    }

    private fun drain(records: MutableList<JournalRecord>) {
        if (records.isEmpty()) return
        while (journals.history.pending() > properties.maxPendingRecords / 2) Thread.sleep(250)
        store.assertOwnership()
        journals.history.append(records)
        records.clear()
    }

    private fun checkpoint(coverage: Coverage) {
        journals.history.append(listOf(JournalRecord(RecordKind.COVERAGE, coverage = coverage)))
    }

    private fun request(url: String) = HttpRequest.newBuilder(URI.create(url))
        .timeout(Duration.ofMinutes(5)).GET().build()
    private fun millis(date: LocalDate) = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private data class Archive(val period: String, val date: String, val key: String, val start: Long, val end: Long)
}
