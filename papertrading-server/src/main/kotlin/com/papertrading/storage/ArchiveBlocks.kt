package com.papertrading.storage

import java.nio.ByteBuffer

internal data class Upload(val key: CandleObjectKey, val revision: Long, val bytes: ByteArray)

/** One durable in-flight body per symbol lets an ambiguous PUT be replayed after a correction or restart. */
internal class ArchiveBlocks(private val store: CandleStore) {
    private val disk = store.disk

    fun prepare(key: CandleObjectKey): Upload {
        val pending = pendingKey(key)
        disk.view { it.get(pending) }?.let { return restore(key, it) }
        val upload = disk.view { view ->
            val revision = requireNotNull(view.get("object/${suffix(key)}")).text().toLong()
            val number = view.get("pack-next/${key.symbol}")?.text()?.toLong() ?: 0L
            Upload(key.copy(blockNo = number), revision, store.encode(view, key))
        }
        val record = ByteBuffer.allocate(16 + upload.bytes.size)
            .putLong(requireNotNull(upload.key.blockNo)).putLong(upload.revision).put(upload.bytes)
        disk.update { it.put(pending, record.array()) }
        return upload
    }

    private fun restore(key: CandleObjectKey, record: ByteArray): Upload {
        val buffer = ByteBuffer.wrap(record)
        val number = buffer.long
        val revision = buffer.long
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return Upload(key.copy(blockNo = number), revision, bytes)
    }

    fun confirm(upload: Upload, checksum: String) = disk.update { tx ->
        val key = upload.key
        val number = requireNotNull(key.blockNo)
        val suffix = suffix(key)
        tx.remove(pendingKey(key))
        tx.put("pack-next/${key.symbol}", Math.incrementExact(number).toString().bytes())
        tx.put("pack-expiry/$suffix/${stamp(number)}", byteArrayOf())
        // An in-flight correction consumes a new immutable block before the day is published.
        if (tx.get("object/$suffix")?.text()?.toLong() == upload.revision) {
            tx.put("pack-receipt/$suffix", upload.revision.toString().bytes())
            tx.put("pack/${key.symbol}/${stamp(key.day)}", "$number:$checksum".bytes())
        }
    }

    fun expireBefore(cutoff: Long, storage: CandleObjectStorage) {
        val end = "pack-expiry/${stamp(minOf(cutoff, store.localFrom()))}"
        while (true) {
            val entries = disk.view { view -> view.scan("pack-expiry/", end) { rows -> rows.take(64).toList() } }
            if (entries.isEmpty()) return
            for (entry in entries) {
                val (_, day, symbol, number) = entry.key.split('/')
                storage.delete(CandleObjectKey(symbol, day.toLong(), number.toLong()))
                disk.update { tx ->
                    tx.remove(entry.key)
                    tx.remove("pack/$symbol/$day")
                }
            }
        }
    }

    private fun pendingKey(key: CandleObjectKey) = "pack-upload/${suffix(key)}"
    private fun suffix(key: CandleObjectKey) = "${stamp(key.day)}/${key.symbol}"
}
