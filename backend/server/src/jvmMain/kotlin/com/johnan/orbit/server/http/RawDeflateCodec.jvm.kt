package com.johnan.orbit.server.http

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

actual object RawDeflateCodec {
    actual fun deflateRaw(
        input: ByteArray,
        level: Int,
    ): ByteArray {
        val deflater = Deflater(level.coerceIn(0, 9), true)
        try {
            deflater.setInput(input)
            val out = ByteArrayOutputStream(maxOf(16, input.size / 2))
            val buffer = ByteArray(4096)
            while (true) {
                val n = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
                if (n > 0) {
                    out.write(buffer, 0, n)
                }
                if (n < buffer.size && deflater.needsInput()) {
                    break
                }
            }
            return stripRfc7692Trailer(out.toByteArray())
        } finally {
            deflater.end()
        }
    }

    actual fun inflateRaw(
        input: ByteArray,
        maxOutputBytes: Int,
    ): ByteArray {
        require(maxOutputBytes >= 0) { "maxOutputBytes must be >= 0" }
        if (input.isEmpty()) return ByteArray(0)

        val fullInput = appendRfc7692Trailer(input)
        val inflater = Inflater(true)
        try {
            inflater.setInput(fullInput)
            val out = ByteArrayOutputStream(minOf(maxOutputBytes, maxOf(16, input.size * 2)))
            val buffer = ByteArray(4096)
            var totalOut = 0
            while (true) {
                val n =
                    try {
                        inflater.inflate(buffer)
                    } catch (e: DataFormatException) {
                        throw IllegalStateException("Corrupt deflate payload", e)
                    }
                if (n > 0) {
                    if (n > maxOutputBytes - totalOut) {
                        throw IllegalStateException(
                            "Inflated payload exceeds maxOutputBytes ($maxOutputBytes)",
                        )
                    }
                    out.write(buffer, 0, n)
                    totalOut += n
                }
                if ((n == 0 && inflater.finished()) || (n == 0 && inflater.needsInput())) {
                    break
                }
                if (n == 0 && inflater.needsDictionary()) {
                    throw IllegalStateException("Unexpected deflate dictionary requirement")
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}
