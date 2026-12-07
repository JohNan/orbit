package com.johnan.orbit.server.protocol

import com.johnan.orbit.server.session.QueryResponseFilter
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TtyProtocolTest {
    @Test
    fun decodeStandardAndDoubleBraceHandshake() {
        val standard = TtyProtocol.decodeClientFrame("""{"columns":120,"rows":40}""".encodeToByteArray())
        assertEquals(ClientFrame.Handshake(120, 40), standard)

        // Frontend main.ts sends '{' + JSON.stringify({columns, rows})
        val doubleBrace = TtyProtocol.decodeClientFrame("""{{"columns":132,"rows":44}""".encodeToByteArray())
        assertEquals(ClientFrame.Handshake(132, 44), doubleBrace)

        val emptyJson = TtyProtocol.decodeClientFrame("{}".encodeToByteArray())
        assertEquals(ClientFrame.Handshake(80, 24), emptyJson)
    }

    @Test
    fun decodeClampsHandshakeAndResizeDimensions() {
        val tinyHandshake = TtyProtocol.decodeClientFrame("""{"columns":2,"rows":1}""".encodeToByteArray())
        assertEquals(ClientFrame.Handshake(TtyProtocol.MIN_COLS, TtyProtocol.MIN_ROWS), tinyHandshake)

        val hugeResize = TtyProtocol.decodeClientFrame("""1{"columns":999,"rows":800}""".encodeToByteArray())
        assertEquals(ClientFrame.Resize(TtyProtocol.MAX_COLS, TtyProtocol.MAX_ROWS), hugeResize)

        val tinyResize = TtyProtocol.decodeClientFrame("""1{"columns":-5,"rows":0}""".encodeToByteArray())
        assertEquals(ClientFrame.Resize(TtyProtocol.MIN_COLS, TtyProtocol.MIN_ROWS), tinyResize)
    }

    @Test
    fun decodeInputPauseResumeAndInvalidFrames() {
        val input = TtyProtocol.decodeClientFrame("0ls -la\r".encodeToByteArray())
        val parsedInput = assertIs<ClientFrame.Input>(input)
        assertEquals("ls -la\r", parsedInput.data.decodeToString())

        val heartbeat = TtyProtocol.decodeClientFrame("0".encodeToByteArray())
        val parsedHeartbeat = assertIs<ClientFrame.Input>(heartbeat)
        assertEquals(0, parsedHeartbeat.data.size)

        assertEquals(ClientFrame.Pause, TtyProtocol.decodeClientFrame("2".encodeToByteArray()))
        assertEquals(ClientFrame.Resume(), TtyProtocol.decodeClientFrame("3".encodeToByteArray()))
        assertEquals(ClientFrame.Resume(), TtyProtocol.decodeClientFrame("3   ".encodeToByteArray()))
        assertEquals(ClientFrame.Resume(), TtyProtocol.decodeClientFrame("3not-json".encodeToByteArray()))
        assertNull(TtyProtocol.decodeClientFrame(ByteArray(0)))
        assertNull(TtyProtocol.decodeClientFrame("9unknown".encodeToByteArray()))
    }

    @Test
    fun decodeExtendedHandshakeAndResumeSyncFields() {
        val handshake =
            TtyProtocol.decodeClientFrame(
                (
                    """{{"columns":120,"rows":40,"lastSeq":42,"sessionEpoch":" 1700-1 ",""" +
                        """"cachedImages":{"10":" abcd1234 ","0":"bad","-5":"bad","abc":"bad","11":"   "},"sync":true}"""
                ).encodeToByteArray(),
            )
        assertEquals(
            ClientFrame.Handshake(
                cols = 120,
                rows = 40,
                lastSeq = 42L,
                sessionEpoch = "1700-1",
                cachedImages = mapOf(10 to "abcd1234"),
                sync = true,
            ),
            handshake,
        )

        val malformedHandshake = TtyProtocol.decodeClientFrame("{not-json".encodeToByteArray())
        assertEquals(ClientFrame.Handshake(TtyProtocol.DEFAULT_COLS, TtyProtocol.DEFAULT_ROWS), malformedHandshake)

        val resume =
            TtyProtocol.decodeClientFrame(
                """3{"lastSeq":99,"sessionEpoch":" ep-2 ","cachedImages":{"7":"deadbeef","bad":"ignored","0":"zero"}}"""
                    .encodeToByteArray(),
            )
        assertEquals(
            ClientFrame.Resume(
                lastSeq = 99L,
                sessionEpoch = "ep-2",
                cachedImages = mapOf(7 to "deadbeef"),
            ),
            resume,
        )

        val oversizedEntries =
            (1..(TtyProtocol.MAX_CACHED_IMAGES + 25)).joinToString(",") { idx ->
                """"$idx":"digest-$idx""""
            }
        val oversizedDigest = "x".repeat(TtyProtocol.MAX_IMAGE_DIGEST_LENGTH + 1)
        val cappedResume =
            TtyProtocol.decodeClientFrame(
                """3{"cachedImages":{"9999":"$oversizedDigest",$oversizedEntries}}""".encodeToByteArray(),
            ) as ClientFrame.Resume
        assertEquals(TtyProtocol.MAX_CACHED_IMAGES, cappedResume.cachedImages.size)
        assertFalse(9999 in cappedResume.cachedImages)
    }

    @Test
    fun encodeAndDecodeSyncMetaAndSequencedOutput() {
        val meta =
            SyncMetaPayload(
                epoch = "1000-2",
                seq = 17L,
                mode = "snapshot",
                images = mapOf(1 to "0123456789abcdef"),
                skippedImages = listOf(1),
            )
        val encodedMeta = TtyProtocol.encodeSyncMeta(meta)
        assertEquals(TtyProtocol.SERVER_SYNC_META, encodedMeta[0])
        assertEquals(meta, TtyProtocol.decodeSyncMeta(encodedMeta))

        val defaultMeta = SyncMetaPayload(epoch = "1000-1", seq = 0L, mode = "delta")
        val encodedDefaultMeta = TtyProtocol.encodeSyncMeta(defaultMeta)
        val jsonText = encodedDefaultMeta.decodeToString(1, encodedDefaultMeta.size)
        assertTrue(jsonText.contains(""""images":{}"""))
        assertTrue(jsonText.contains(""""skippedImages":[]"""))
        assertEquals(defaultMeta, TtyProtocol.decodeSyncMeta(encodedDefaultMeta))

        assertNull(TtyProtocol.decodeSyncMeta("3".encodeToByteArray()))
        assertNull(TtyProtocol.decodeSyncMeta("3{bad".encodeToByteArray()))
        assertNull(TtyProtocol.decodeSyncMeta("0hello".encodeToByteArray()))

        val rawPayload = "xxhello worldyy".encodeToByteArray()
        val seqNum = 0x0102030405060708L
        val seqFrame = TtyProtocol.encodeSequencedOutput(seqNum, rawPayload, offset = 2, length = 11)
        assertEquals(TtyProtocol.SERVER_OUTPUT_SEQ, seqFrame[0])
        assertEquals(9 + 11, seqFrame.size)
        val decoded = TtyProtocol.decodeSequencedOutput(seqFrame)
        assertIs<Pair<Long, ByteArray>>(decoded)
        assertEquals(seqNum, decoded.first)
        assertContentEquals("hello world".encodeToByteArray(), decoded.second)

        val emptySeq = TtyProtocol.encodeSequencedOutput(0L, ByteArray(0))
        assertEquals(9, emptySeq.size)
        val decodedEmpty = TtyProtocol.decodeSequencedOutput(emptySeq)
        assertIs<Pair<Long, ByteArray>>(decodedEmpty)
        assertEquals(0L, decodedEmpty.first)
        assertEquals(0, decodedEmpty.second.size)

        assertNull(TtyProtocol.decodeSequencedOutput(ByteArray(8)))
        assertNull(TtyProtocol.decodeSequencedOutput("012345678".encodeToByteArray()))
    }

    @Test
    fun encodeOutputAndTitleUseAsciiCommandPrefixes() {
        val encodedOut = TtyProtocol.encodeOutput("hello".encodeToByteArray())
        assertEquals('0'.code.toByte(), encodedOut[0])
        assertEquals("hello", encodedOut.decodeToString(1, encodedOut.size))

        val encodedTitle = TtyProtocol.encodeTitle("⚙ working | orbit")
        assertEquals('1'.code.toByte(), encodedTitle[0])
        assertEquals("⚙ working | orbit", encodedTitle.decodeToString(1, encodedTitle.size))
    }

    @Test
    fun queryResponseFilterMatchesDeviceReportsAndRejectsUserInput() {
        val positiveCases =
            listOf(
                "\u001B[?1;2c",
                "\u001B[>0;10;0c",
                "\u001B[24;80R",
                "\u001B[?12;5R",
                "\u001B[0n",
                "\u001B[?2026;1\$y",
                "\u001B[4;384;640t",
                "\u001B[6;16;8t",
                "\u001B[8;24;80t",
                "\u001BP>|kmp-terminal(0.3.11)\u001B\\",
                "\u001BP1+r544E=787465726D\u001B\\",
                "\u001B]10;rgb:e2e2/e8e8/f0f0\u001B\\",
                "\u001B]11;rgb:0909/0d0d/1616\u0007",
                "\u001B[?31u",
                "\u001B_Gi=7;OK\u001B\\",
                "\u001B[?1;0c\u001B[24;1R",
            )
        for (sample in positiveCases) {
            assertTrue(
                QueryResponseFilter.isTerminalQueryResponse(sample.encodeToByteArray()),
                "Expected query response match for: ${sample.replace("\u001B", "<ESC>")}",
            )
        }

        val negativeCases =
            listOf(
                "",
                "ls -la\r",
                "\u001B",
                "\u001B[A",
                "\u001B[1;2A",
                "\u001B[13;2u",
                "\u001B[<0;10;5M",
                "\u001B[<0;10;5m",
                "\u001B[?1;0cuser-typed",
            )
        for (sample in negativeCases) {
            assertFalse(
                QueryResponseFilter.isTerminalQueryResponse(sample.encodeToByteArray()),
                "Did not expect query response match for: ${sample.replace("\u001B", "<ESC>")}",
            )
        }
    }
}
