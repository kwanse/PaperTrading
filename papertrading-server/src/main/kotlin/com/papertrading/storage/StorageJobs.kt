package com.papertrading.storage

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

@Component
class StorageJobs(
    private val journals: Journals,
    private val writer: BatchWriter,
    private val materializer: Materializer,
    private val store: CandleStore,
    private val archive: DailyCandleArchive,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val errors = ConcurrentHashMap<String, String>()
    val error: String? get() = errors.values.firstOrNull()

    @Volatile private var archiveNeedsRetry = true

    @Scheduled(cron = "0 0 0 * * *", zone = "UTC")
    @Synchronized fun archiveClosedDays() = guarded("dailyArchive") {
        archiveNeedsRetry = true
        val cleaned = archive.run {
            val targets = listOf(journals.live, journals.history).associateWith { it.lastSequence() }
            for ((journal, tail) in targets) {
                while (!journal.acknowledgedThrough(tail)) writer.flush(journal)
            }
        }
        archiveNeedsRetry = !cleaned
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 5000)
    fun recoverDailyArchive() {
        if (archiveNeedsRetry) archiveClosedDays()
    }

    @Scheduled(fixedDelay = 250) fun flushLive() = guarded("live") {
        writer.flush(journals.live)
    }

    @Scheduled(fixedDelay = 100) fun flushHistory() = guarded("history") {
        writer.flush(journals.history)
    }

    @Scheduled(fixedDelay = 100) fun aggregate() = guarded("aggregation") {
        store.assertOwnership()
        repeat(30) { if (!materializer.next()) return@guarded }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000) fun maintain() = guarded("retention") {
        store.assertOwnership()
        store.trimExpired()
    }

    @Scheduled(fixedDelay = 86400000, initialDelay = 3600000) fun partitions() = guarded("partitions") {
        store.assertOwnership()
        store.ensurePartitions()
    }

    private fun guarded(name: String, action: () -> Unit) {
        try {
            action()
            errors.remove(name)
        } catch (failure: Exception) {
            val message = failure.message ?: failure.javaClass.simpleName
            if (errors.put(name, message) != message) {
                logger.error("{} 시장 데이터 저장 작업 실패; 체크포인트부터 재시도합니다", name, failure)
            }
        }
    }
}
