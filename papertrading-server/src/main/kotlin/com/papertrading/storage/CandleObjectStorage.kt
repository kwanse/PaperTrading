package com.papertrading.storage

import com.papertrading.MarketProperties
import org.springframework.stereotype.Component
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat

/** A null block number identifies a legacy per-day object. */
data class CandleObjectKey(val symbol: String, val day: Long, val blockNo: Long? = null)
data class CandlePack(val key: CandleObjectKey, val checksum: String)

interface CandleObjectStorage {
    /** A successful PUT returns the SHA-256 of the bytes received at this key. */
    fun put(key: CandleObjectKey, bytes: ByteArray): String
    fun read(pack: CandlePack): ByteArray?
    fun readRange(packs: List<CandlePack>): List<ByteArray?> = packs.map(::read)
    fun delete(key: CandleObjectKey)
}

internal fun sha256(bytes: ByteArray): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

@Component
class PackCandleObjectStorage(properties: MarketProperties, private val http: HttpClient) : CandleObjectStorage {
    private val baseUrl = properties.packStorageUrl.trimEnd('/')

    private val token = properties.packStorageTokenFile.takeIf { it.isNotBlank() }?.let {
        val uri = URI.create(baseUrl)
        require(uri.scheme == "https" || uri.host in setOf("localhost", "127.0.0.1", "[::1]")) {
            "원격 PackStorage 토큰 전송에는 HTTPS가 필요합니다"
        }
        Files.readAllLines(Path.of(it)).single().trim().also { value -> require(value.isNotBlank()) }
    }

    override fun put(key: CandleObjectKey, bytes: ByteArray): String {
        requireNotNull(key.blockNo)
        val pack = CandlePack(key, sha256(bytes))
        val upload = request(pack).timeout(Duration.ofMinutes(3)).header("Content-Type", "application/octet-stream")
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build()
        val status = http.send(upload, HttpResponse.BodyHandlers.discarding()).statusCode()
        if (status != 201 && status != 204) throw IOException("PackStorage PUT ${key.symbol}: HTTP $status")
        if (read(pack) == null) throw IOException("PackStorage 업로드 확인 실패: $key")
        return pack.checksum
    }

    override fun read(pack: CandlePack): ByteArray? {
        val response = http.send(request(pack).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
        return when (val status = response.statusCode()) {
            200 -> response.body().also {
                if (sha256(it) != pack.checksum) throw IOException("PackStorage 체크섬 불일치: ${pack.key}")
            }
            404 -> null
            else -> throw IOException("PackStorage GET ${pack.key}: HTTP $status")
        }
    }

    override fun readRange(packs: List<CandlePack>): List<ByteArray> {
        val key = packs.first().key
        val first = requireNotNull(key.blockNo)
        require(packs.indices.all { i ->
            val current = packs[i].key
            current.symbol == key.symbol && current.blockNo == first + i
        })
        val query = "&first=$first&count=${packs.size}"
        val request = request("", "candles/${key.symbol}", query).GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofByteArray())
        if (response.statusCode() != 200) throw IOException("PackStorage range HTTP ${response.statusCode()}")
        return decodeRange(packs, response.body())
    }

    internal fun decodeRange(packs: List<CandlePack>, body: ByteArray): List<ByteArray> {
        val buffer = ByteBuffer.wrap(body)
        if (buffer.remaining() < packs.size * Int.SIZE_BYTES) throw IOException("PackStorage 길이 표 누락")
        val sizes = IntArray(packs.size) { buffer.int }
        if (sizes.any { it < 0 } || sizes.sumOf { it.toLong() } != buffer.remaining().toLong()) {
            throw IOException("PackStorage 범위 길이 불일치")
        }
        return packs.mapIndexed { i, pack ->
            val bytes = ByteArray(sizes[i])
            buffer.get(bytes)
            if (sha256(bytes) != pack.checksum) throw IOException("PackStorage 체크섬 불일치: ${pack.key}")
            bytes
        }
    }

    override fun delete(key: CandleObjectKey) {
        val number = requireNotNull(key.blockNo)
        val request = request("/$number", "candles/${key.symbol}").DELETE().build()
        val status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
        if (status != 204) throw IOException("PackStorage DELETE ${key.symbol} HTTP $status")
    }

    private fun request(pack: CandlePack): HttpRequest.Builder {
        val key = pack.key
        if (key.blockNo == null) return request("/0", "candles/${key.symbol}/${key.day}/${pack.checksum}")
        return request("/${key.blockNo}", "candles/${key.symbol}")
    }

    private fun request(path: String, name: String, query: String = ""): HttpRequest.Builder {
        val key = URLEncoder.encode(name, Charsets.UTF_8)
        val uri = URI.create("$baseUrl/v1/blocks$path?key=$key$query")
        val builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
        if (token != null) builder.header("Authorization", "Bearer $token")
        return builder
    }
}
