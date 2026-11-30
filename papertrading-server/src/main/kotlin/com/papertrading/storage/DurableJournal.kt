package com.papertrading.storage

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.MarketProperties
import com.papertrading.market.JournalEntry
import com.papertrading.market.JournalRecord
import jakarta.annotation.PreDestroy
import org.rocksdb.Options
import org.rocksdb.RocksDB
import org.rocksdb.WriteBatch
import org.rocksdb.WriteOptions
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class JournalFullException : IllegalStateException("시세 저장 대기열 또는 디스크 여유 공간이 부족합니다")

class DurableJournal(
    private val directory: Path,
    private val mapper: ObjectMapper,
    private val limits: JournalLimits,
) : AutoCloseable {
    companion object { init { RocksDB.loadLibrary() } }

    private val options = Options().setCreateIfMissing(true)
    private val writes = WriteOptions().setSync(true).setDisableWAL(false)
    private val database: RocksDB
    val producer: UUID
    private var next: Long
    private var acknowledged: Long

    init {
        Files.createDirectories(directory)
        database = RocksDB.open(options, directory.toString())
        producer = database.get(bytes("producer"))?.let { UUID.fromString(String(it)) } ?: UUID.randomUUID()
        next = database.get(bytes("next"))?.let { String(it).toLong() } ?: 1
        acknowledged = database.get(bytes("ack"))?.let { String(it).toLong() } ?: 0
        database.put(writes, bytes("producer"), bytes(producer.toString()))
    }

    @Synchronized fun append(records: List<JournalRecord>) {
        if (records.isEmpty()) return
        if (pending() + records.size > limits.maxPending || freeBytes() < limits.minFreeBytes) {
            throw JournalFullException()
        }
        val end = next + records.size
        WriteBatch().use { batch ->
            records.forEachIndexed { index, record ->
                batch.put(key(next + index), mapper.writeValueAsBytes(record))
            }
            batch.put(bytes("next"), bytes(end.toString()))
            database.write(writes, batch)
        }
        next = end
    }

    @Synchronized fun read(limit: Int): List<JournalEntry> {
        val entries = mutableListOf<JournalEntry>()
        database.newIterator().use { iterator ->
            iterator.seek(key(acknowledged + 1))
            while (iterator.isValid && entries.size < limit && String(iterator.key()).startsWith("q")) {
                entries += JournalEntry(
                    String(iterator.key()).substring(1).toLong(),
                    mapper.readValue(iterator.value(), JournalRecord::class.java),
                )
                iterator.next()
            }
            iterator.status()
        }
        return entries
    }

    // Called only after the database transaction commits. Sequence keys are immutable;
    // deleting an acknowledged entry cannot delete a later correction of the same candle.
    @Synchronized fun acknowledge(sequence: Long) {
        require(sequence < next)
        if (sequence <= acknowledged) return
        WriteBatch().use { batch ->
            batch.deleteRange(key(acknowledged + 1), key(sequence + 1))
            batch.put(bytes("ack"), bytes(sequence.toString()))
            database.write(writes, batch)
        }
        acknowledged = sequence
    }

    @Synchronized fun firstCandleDay(): Long? {
        var oldest: Long? = null
        database.newIterator().use { rows ->
            rows.seek(key(acknowledged + 1))
            while (rows.isValid && rows.key().firstOrNull() == 'q'.code.toByte()) {
                val record = mapper.readValue(rows.value(), JournalRecord::class.java)
                record.bar?.let { oldest = minOf(oldest ?: it.time, it.time) }
                rows.next()
            }
            rows.status()
        }
        return oldest?.let(com.papertrading.market.Interval.DAY::start)
    }

    @Synchronized fun acknowledgedSequence(): Long = acknowledged
    @Synchronized fun lastSequence(): Long = next - 1
    @Synchronized fun acknowledgedThrough(sequence: Long): Boolean = acknowledged >= sequence
    @Synchronized fun pending(): Long = next - acknowledged - 1
    fun freeBytes(): Long = Files.getFileStore(directory).usableSpace
    private fun key(sequence: Long) = bytes("q%020d".format(sequence))
    private fun bytes(value: String) = value.toByteArray(Charsets.UTF_8)

    @Synchronized override fun close() {
        database.close()
        writes.close()
        options.close()
    }
}

data class JournalLimits(val maxPending: Long, val minFreeBytes: Long)

@Component
class Journals(properties: MarketProperties, mapper: ObjectMapper) {
    private val root = Path.of(properties.journalPath)
    private val limits = JournalLimits(properties.maxPendingRecords, properties.minFreeDiskBytes)
    val live = DurableJournal(root.resolve("live"), mapper, limits)
    val history = DurableJournal(root.resolve("history"), mapper, limits)

    @PreDestroy fun close() {
        history.close()
        live.close()
    }
}
