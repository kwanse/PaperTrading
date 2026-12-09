package com.papertrading.trading

import com.github.benmanes.caffeine.cache.Caffeine
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

@Component
class OrderTimings(registry: MeterRegistry, private val clock: Clock) {
    private data class Key(val member: UUID, val order: UUID, val version: Int)
    private val commits = Caffeine.newBuilder().maximumSize(20_000).expireAfterWrite(Duration.ofMinutes(1))
        .build<Key, Long>()
    private val toCommit = registry.timer("paper.trading.book.to.commit")

    fun track(member: UUID, receipt: Receipt, receivedAt: Long) {
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                val now = clock.millis()
                commits.put(Key(member, receipt.requestId, receipt.version), now)
                toCommit.record((now - receivedAt).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            }
        })
    }

    fun committedAt(member: UUID, receipt: Receipt): Long? =
        commits.getIfPresent(Key(member, receipt.requestId, receipt.version))
}
