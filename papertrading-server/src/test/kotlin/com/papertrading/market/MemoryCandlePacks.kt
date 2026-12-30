package com.papertrading.market

import com.papertrading.storage.*

internal class MemoryCandlePacks : CandleObjectStorage {
    private val objects = mutableMapOf<CandlePack, ByteArray>()

    override fun put(key: CandleObjectKey, bytes: ByteArray): String {
        val checksum = sha256(bytes)
        objects[CandlePack(key, checksum)] = bytes
        return checksum
    }

    override fun delete(key: CandleObjectKey) { objects.keys.removeIf { it.key == key } }
    override fun read(pack: CandlePack) = objects[pack]
}
