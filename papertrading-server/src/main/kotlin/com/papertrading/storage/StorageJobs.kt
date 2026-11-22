package com.papertrading.storage

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class StorageJobs(
    private val journals: Journals,
    private val writer: BatchWriter,
    private val materializer: Materializer,
    private val store: CandleStore,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    @Volatile final var error: String? = null
        private set

    @Scheduled(fixedDelay = 250) fun flushLive() = guarded {
        writer.flush(journals.live)
    }

    @Scheduled(fixedDelay = 100) fun flushHistory() = guarded {
        writer.flush(journals.history)
    }

    @Scheduled(fixedDelay = 100) fun aggregate() = guarded {
        store.assertOwnership()
        repeat(30) { if (!materializer.next()) return@guarded }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000) fun maintain() = guarded {
        store.assertOwnership()
        store.ensurePartitions()
        store.trimExpired()
    }

    private fun guarded(action: () -> Unit) {
        try {
            action()
            error = null
        } catch (failure: Exception) {
            error = failure.message ?: failure.javaClass.simpleName
            logger.error("시장 데이터 저장 작업 실패; 체크포인트부터 재시도합니다", failure)
        }
    }
}
