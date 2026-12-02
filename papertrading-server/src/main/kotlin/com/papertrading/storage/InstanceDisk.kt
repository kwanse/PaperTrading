package com.papertrading.storage

import org.rocksdb.*
import java.nio.file.Files
import java.nio.file.Path

internal fun stamp(value: Long) = value.toString().padStart(19, '0')
internal fun String.bytes() = toByteArray(Charsets.UTF_8)
internal fun ByteArray.text() = toString(Charsets.UTF_8)
internal fun afterPrefix(prefix: String) = prefix.removeSuffix("/") + "0"
internal data class DiskEntry(val key: String, val value: ByteArray)

/** An iterator is valid only for the duration of the callback. */
internal open class DiskView(
    protected val db: RocksDB,
    protected val options: ReadOptions,
) {
    open fun get(key: String): ByteArray? = db.get(options, key.bytes())
    protected open fun iterator(): RocksIterator = db.newIterator(options)

    fun <T> scan(from: String, before: String, reverse: Boolean = false, read: (Sequence<DiskEntry>) -> T): T =
        iterator().use { it ->
            val lower = from.bytes()
            val upper = before.bytes()
            if (reverse) {
                it.seekForPrev(upper)
                if (it.isValid && it.key().contentEquals(upper)) it.prev()
            } else it.seek(lower)
            val rows = sequence {
                while (it.isValid) {
                    val key = it.key()
                    if (java.util.Arrays.compareUnsigned(key, lower) < 0 ||
                        java.util.Arrays.compareUnsigned(key, upper) >= 0) break
                    yield(DiskEntry(key.text(), it.value()))
                    if (reverse) it.prev() else it.next()
                }
            }
            read(rows).also { _ -> it.status() }
        }

    fun entries(prefix: String): List<DiskEntry> = scan(prefix, afterPrefix(prefix)) { it.toList() }
    fun latest(prefix: String, before: String) = scan(prefix, before, true) { it.firstOrNull() }
}

internal class DiskUpdate(db: RocksDB, options: ReadOptions, private val changes: WriteBatchWithIndex) :
    DiskView(db, options) {
    override fun get(key: String): ByteArray? = changes.getFromBatchAndDB(db, options, key.bytes())
    override fun iterator(): RocksIterator = changes.newIteratorWithBase(db.newIterator(options))
    fun put(key: String, value: ByteArray) = changes.put(key.bytes(), value)
    fun remove(key: String) = changes.delete(key.bytes())
}

internal class InstanceDisk(path: Path) : AutoCloseable {
    companion object { init { RocksDB.loadLibrary() } }

    private val options = Options().setCreateIfMissing(true)
    private val writes = WriteOptions().setSync(true)
    private val db: RocksDB

    init {
        Files.createDirectories(path)
        db = RocksDB.open(options, path.toString())
    }

    fun <T> view(read: (DiskView) -> T): T {
        val snapshot = db.snapshot
        return try {
            ReadOptions().setSnapshot(snapshot).use { read(DiskView(db, it)) }
        } finally {
            db.releaseSnapshot(snapshot)
        }
    }

    @Synchronized fun <T> update(write: (DiskUpdate) -> T): T = WriteBatchWithIndex(true).use { batch ->
        ReadOptions().use { opts ->
            write(DiskUpdate(db, opts, batch)).also { if (batch.count() > 0) db.write(writes, batch) }
        }
    }

    @Synchronized fun prune(ranges: List<Pair<String, String>>, cursor: String, next: Long) {
        WriteBatch().use { batch ->
            for ((start, end) in ranges) batch.deleteRange(start.bytes(), end.bytes())
            batch.put(cursor.bytes(), next.toString().bytes())
            db.write(writes, batch)
        }
    }

    fun compact(start: String, end: String) = db.compactRange(start.bytes(), end.bytes())

    override fun close() {
        db.close()
        writes.close()
        options.close()
    }
}
