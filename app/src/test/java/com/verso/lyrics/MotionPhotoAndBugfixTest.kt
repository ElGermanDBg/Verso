package com.verso.lyrics

import com.verso.lyrics.model.LyricLine
import com.verso.lyrics.render.MotionPhotoExtractor
import com.verso.lyrics.ui.finalizeTapSyncedLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPhotoAndBugfixTest {

    private fun fakeMp4(brand: String = "isom", totalSize: Int = 2048): ByteArray {
        val mp4 = ByteArray(totalSize)
        // Big-endian box size = 24
        mp4[0] = 0
        mp4[1] = 0
        mp4[2] = 0
        mp4[3] = 24
        "ftyp".toByteArray(Charsets.US_ASCII).copyInto(mp4, 4)
        brand.padEnd(4, ' ').take(4).toByteArray(Charsets.US_ASCII).copyInto(mp4, 8)
        return mp4
    }

    @Test
    fun findEmbeddedMp4OffsetDetectsSamsungMarker() {
        val prefix = ByteArray(100) { 0x11 }
        val marker = "MotionPhoto_Data".toByteArray(Charsets.US_ASCII)
        val mp4 = fakeMp4("mp42", 1600)
        val combined = prefix + marker + mp4

        val offset = MotionPhotoExtractor.findEmbeddedMp4Offset(combined)
        assertNotNull(offset)
        assertEquals(prefix.size + marker.size, offset)
    }

    @Test
    fun findEmbeddedMp4OffsetDetectsGoogleXmpV1() {
        val mp4 = fakeMp4("isom", 1500)
        val xmp = """<?xpacket?><x:xmpmeta GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${mp4.size}"/>""".toByteArray(Charsets.ISO_8859_1)
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + xmp + ByteArray(64)
        val combined = header + mp4

        val offset = MotionPhotoExtractor.findEmbeddedMp4Offset(combined)
        assertEquals(header.size, offset)
    }

    @Test
    fun findEmbeddedMp4OffsetDetectsGoogleXmpV2WithReorderedAttrs() {
        val mp4 = fakeMp4("isom", 1800)
        val xmp = """<?xpacket?><x:xmpmeta GCamera:MotionPhoto="1"><Container:Item Item:Length="${mp4.size}" Item:Semantic="MotionPhoto" Item:Mime="video/mp4"/></x:xmpmeta>""".toByteArray(Charsets.ISO_8859_1)
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + xmp + ByteArray(32)
        val combined = header + mp4

        val offset = MotionPhotoExtractor.findEmbeddedMp4Offset(combined)
        assertEquals(header.size, offset)
    }

    @Test
    fun findEmbeddedMp4OffsetDetectsJpegFtypFallback() {
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(200) { 0x22 }
        val mp4 = fakeMp4("avc1", 1400)
        val combined = header + mp4

        val offset = MotionPhotoExtractor.findEmbeddedMp4Offset(combined)
        assertEquals(header.size, offset)
    }

    @Test
    fun findEmbeddedMp4OffsetReturnsNullForStaticJpeg() {
        val staticJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(2048) { 0x55 }
        assertNull(MotionPhotoExtractor.findEmbeddedMp4Offset(staticJpeg))
        assertNull(MotionPhotoExtractor.findEmbeddedMp4Offset(ByteArray(10)))
    }

    @Test
    fun computeFrameIndexSupportsLoopAndBoomerang() {
        assertEquals(0, MotionPhotoExtractor.computeFrameIndex(0, 1000L, 500L))
        assertEquals(0, MotionPhotoExtractor.computeFrameIndex(10, 0L, 500L))

        // Boomerang: 0 -> 1000ms avanza 0..9, 1000 -> 2000ms retrocede 9..0
        assertEquals(0, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 0L, boomerang = true))
        assertEquals(9, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 1000L, boomerang = true))
        assertEquals(4, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 1500L, boomerang = true))
        assertEquals(0, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 2000L, boomerang = true))

        // Normal loop
        assertEquals(0, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 0L, boomerang = false))
        assertEquals(5, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 500L, boomerang = false))
        assertEquals(0, MotionPhotoExtractor.computeFrameIndex(10, 1000L, 1000L, boomerang = false))
    }

    @Test
    fun finalizeTapSyncedLyricsPreservesOrderForUntaggedLines() {
        val lines = listOf(
            LyricLine(5_000L, "Línea 1"),
            LyricLine(9_000L, "Línea 2"),
            LyricLine(0L, "Línea 3 sin marcar"),
            LyricLine(0L, "Línea 4 sin marcar")
        )

        val result = finalizeTapSyncedLyrics(lines, taggedCount = 2)
        assertEquals(
            listOf("Línea 1", "Línea 2", "Línea 3 sin marcar", "Línea 4 sin marcar"),
            result.map { it.text }
        )
        assertEquals(listOf(5_000L, 9_000L, 11_000L, 13_000L), result.map { it.timeMs })
    }
}
