package com.papertrading.storage

import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import com.papertrading.market.Bar
import com.papertrading.market.Interval
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigDecimal
import java.math.BigInteger

internal const val DAY_MILLIS = 86_400_000L

/** One UTC day of ordered, possibly sparse, one-second bars. */
object DailyCandleCodec {
    private const val FORMAT_V1 = 0x50544331 // PTC1
    private const val COMPRESSION_LEVEL = 9

    fun encode(day: Long, bars: Sequence<Bar>): ByteArray {
        require(day >= 0 && Interval.DAY.start(day) == day)
        val bytes = ByteArrayOutputStream()
        val compressed = ZstdOutputStream(bytes, COMPRESSION_LEVEL).setChecksum(true)
        DataOutputStream(compressed.buffered()).use { out ->
            out.writeInt(FORMAT_V1)
            out.writeLong(day)
            var previous = day - 1000
            var close = BigDecimal.ZERO
            for (bar in bars) {
                require(bar.time in day until day + DAY_MILLIS && bar.time > previous)
                out.writeInt(((bar.time - previous) / 1000).toInt())
                out.decimal(bar.open - close)
                out.decimal(bar.high - bar.open)
                out.decimal(bar.low - bar.open)
                out.decimal(bar.close - bar.open)
                out.decimal(bar.volume)
                out.decimal(bar.quoteVolume)
                out.writeLong(bar.samples)
                out.writeBoolean(bar.complete)
                previous = bar.time
                close = bar.close
            }
            out.writeInt(0)
        }
        return bytes.toByteArray()
    }

    fun decode(day: Long, bytes: ByteArray, consume: (Bar) -> Unit) {
        DataInputStream(ZstdInputStream(bytes.inputStream()).buffered()).use { input ->
            check(input.readInt() == FORMAT_V1 && input.readLong() == day) { "캔들 파일 헤더 불일치" }
            var time = day - 1000
            var close = BigDecimal.ZERO
            while (true) {
                val delta = input.readInt()
                if (delta == 0) break
                time += delta * 1000L
                check(delta > 0 && time in day until day + DAY_MILLIS) { "잘못된 초봉 시각" }
                val open = close + input.decimal()
                val high = open + input.decimal()
                val low = open + input.decimal()
                close = open + input.decimal()
                consume(Bar(time, open, high, low, close, input.decimal(), input.decimal(),
                    input.readLong(), input.readBoolean()))
            }
            check(input.read() == -1) { "캔들 파일 끝에 추가 데이터가 있습니다" }
        }
    }

    private fun DataOutputStream.decimal(value: BigDecimal) {
        val magnitude = value.unscaledValue().toByteArray()
        writeInt(value.scale())
        writeInt(magnitude.size)
        write(magnitude)
    }

    private fun DataInputStream.decimal(): BigDecimal {
        val scale = readInt()
        val length = readInt()
        // Fits PostgreSQL NUMERIC's full precision, including fractional digits.
        check(length in 1..65_536) { "잘못된 캔들 숫자 길이" }
        val magnitude = ByteArray(length)
        readFully(magnitude)
        return BigDecimal(BigInteger(magnitude), scale)
    }
}
