package com.johnan.orbit.server.http

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.memset
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.Z_SYNC_FLUSH
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream
import platform.zlib.zlibVersion

@OptIn(ExperimentalForeignApi::class)
actual object RawDeflateCodec {
    actual fun deflateRaw(
        input: ByteArray,
        level: Int,
    ): ByteArray =
        memScoped {
            val strm = alloc<z_stream>()
            memset(strm.ptr, 0, sizeOf<z_stream>().convert())
            val initRc =
                deflateInit2_(
                    strm.ptr,
                    level.coerceIn(0, 9),
                    Z_DEFLATED,
                    -15,
                    8,
                    Z_DEFAULT_STRATEGY,
                    zlibVersion()?.toKString(),
                    sizeOf<z_stream>().toInt(),
                )
            check(initRc == Z_OK) { "zlib deflateInit2 failed with code $initRc" }

            try {
                val outBuf = ByteArray(4096)
                val chunks = ArrayList<ByteArray>()
                val totalSize =
                    if (input.isEmpty()) {
                        strm.next_in = null
                        strm.avail_in = 0u
                        runDeflateLoop(strm, outBuf, chunks)
                    } else {
                        input.usePinned { inPin ->
                            strm.next_in = inPin.addressOf(0).reinterpret()
                            strm.avail_in = input.size.convert()
                            runDeflateLoop(strm, outBuf, chunks)
                        }
                    }
                stripRfc7692Trailer(flattenChunks(chunks, totalSize))
            } finally {
                deflateEnd(strm.ptr)
            }
        }

    actual fun inflateRaw(
        input: ByteArray,
        maxOutputBytes: Int,
    ): ByteArray {
        require(maxOutputBytes >= 0) { "maxOutputBytes must be >= 0" }
        if (input.isEmpty()) return ByteArray(0)

        val fullInput = appendRfc7692Trailer(input)
        return memScoped {
            val strm = alloc<z_stream>()
            memset(strm.ptr, 0, sizeOf<z_stream>().convert())
            val initRc =
                inflateInit2_(
                    strm.ptr,
                    -15,
                    zlibVersion()?.toKString(),
                    sizeOf<z_stream>().toInt(),
                )
            check(initRc == Z_OK) { "zlib inflateInit2 failed with code $initRc" }

            try {
                val outBuf = ByteArray(4096)
                val chunks = ArrayList<ByteArray>()
                var totalOut = 0
                fullInput.usePinned { inPin ->
                    outBuf.usePinned { outPin ->
                        strm.next_in = inPin.addressOf(0).reinterpret()
                        strm.avail_in = fullInput.size.convert()
                        while (true) {
                            strm.next_out = outPin.addressOf(0).reinterpret()
                            strm.avail_out = outBuf.size.convert()
                            val rc = inflate(strm.ptr, Z_SYNC_FLUSH)
                            val produced = outBuf.size - strm.avail_out.toInt()
                            if (produced > 0) {
                                check(produced <= maxOutputBytes - totalOut) {
                                    "Inflated payload exceeds maxOutputBytes ($maxOutputBytes)"
                                }
                                chunks.add(outBuf.copyOf(produced))
                                totalOut += produced
                            }
                            when {
                                rc == Z_STREAM_END -> break
                                rc == Z_OK -> if (strm.avail_out > 0u && strm.avail_in == 0u) break
                                rc == Z_BUF_ERROR && strm.avail_in == 0u && strm.avail_out > 0u -> break
                                else -> throw IllegalStateException("zlib inflate failed with code $rc")
                            }
                        }
                    }
                }
                flattenChunks(chunks, totalOut)
            } finally {
                inflateEnd(strm.ptr)
            }
        }
    }

    private fun runDeflateLoop(
        strm: z_stream,
        outBuf: ByteArray,
        chunks: MutableList<ByteArray>,
    ): Int {
        var totalSize = 0
        outBuf.usePinned { outPin ->
            do {
                strm.next_out = outPin.addressOf(0).reinterpret()
                strm.avail_out = outBuf.size.convert()
                val rc = deflate(strm.ptr, Z_SYNC_FLUSH)
                check(rc == Z_OK || rc == Z_BUF_ERROR) {
                    "zlib deflate failed with code $rc"
                }
                val produced = outBuf.size - strm.avail_out.toInt()
                if (produced > 0) {
                    chunks.add(outBuf.copyOf(produced))
                    totalSize += produced
                }
            } while (strm.avail_out == 0u || strm.avail_in > 0u)
        }
        return totalSize
    }
}
