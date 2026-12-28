package com.verso.lyrics.render

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.verso.lyrics.model.PhotoCropRect
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Secuencia de fotogramas decodificada desde el video MP4 embebido en una foto en movimiento
 * (Google Pixel / Android Motion Photo v1/v2 o Samsung Motion Photo).
 */
class MotionPhotoFrames(
    val videoFile: File,
    val frames: List<Bitmap>,
    val durationMs: Long
) {
    fun frameAt(elapsedMs: Long, boomerang: Boolean = true): Bitmap? {
        if (frames.isEmpty()) return null
        val idx = MotionPhotoExtractor.computeFrameIndex(
            frameCount = frames.size,
            durationMs = durationMs,
            elapsedMs = elapsedMs,
            boomerang = boomerang
        )
        return frames.getOrNull(idx)?.takeIf { !it.isRecycled }
    }

    fun recycle() {
        frames.forEach { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}

object MotionPhotoExtractor {

    private const val MAX_FILE_BYTES = 50L * 1024L * 1024L // 50 MB cap
    private const val MIN_MP4_REMAINING_BYTES = 1024
    private const val MOTION_DIR_NAME = "motion_photos"

    private val SAMSUNG_MARKER = "MotionPhoto_Data".toByteArray(Charsets.US_ASCII)
    private val FTYP_MARKER = "ftyp".toByteArray(Charsets.US_ASCII)
    private val KNOWN_BRANDS = setOf(
        "mp41", "mp42", "isom", "iso2", "iso5", "avc1", "M4V ", "qt  ", "3gp4", "3gp5"
    )
    private val MICRO_VIDEO_OFFSET_REGEX = Regex("""GCamera:MicroVideoOffset\s*=\s*"(\d+)"""")
    private val MOTION_PHOTO_V2_FLAG = Regex("""GCamera:MotionPhoto\s*=\s*"1"""")
    private val ITEM_TAG_REGEX = Regex("""<Container:Item\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
    private val ITEM_MIME_VIDEO_REGEX = Regex("""Item:Mime\s*=\s*"video/mp4"""", RegexOption.IGNORE_CASE)
    private val ITEM_LENGTH_REGEX = Regex("""Item:Length\s*=\s*"(\d+)"""")

    /**
     * Calcula el índice de fotograma para [elapsedMs] dentro de [durationMs] con reproducción
     * en bucle normal o tipo boomerang (ida y vuelta suave).
     */
    internal fun computeFrameIndex(
        frameCount: Int,
        durationMs: Long,
        elapsedMs: Long,
        boomerang: Boolean = true
    ): Int {
        if (frameCount <= 1 || durationMs <= 0L) return 0
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        if (!boomerang) {
            val pos = safeElapsed % durationMs
            val frac = pos.toDouble() / durationMs.toDouble()
            return (frac * frameCount).toInt().coerceIn(0, frameCount - 1)
        }
        val cycleMs = durationMs * 2L
        val pos = safeElapsed % cycleMs
        val effectivePos = if (pos <= durationMs) pos else cycleMs - pos
        val frac = effectivePos.toDouble() / durationMs.toDouble()
        return (frac * (frameCount - 1)).toInt().coerceIn(0, frameCount - 1)
    }

    /**
     * Busca el offset donde comienza el contenedor MP4 embebido dentro de los bytes de una imagen.
     * Devuelve `null` si la imagen no es una foto en movimiento válida.
     */
    internal fun findEmbeddedMp4Offset(bytes: ByteArray): Int? {
        if (bytes.size < 32) return null

        // 1) Samsung MotionPhoto_Data marker
        val samsungIdx = indexOfBytes(bytes, SAMSUNG_MARKER, 0)
        if (samsungIdx >= 0) {
            val mp4Start = samsungIdx + SAMSUNG_MARKER.size
            if (isValidFtypAt(bytes, mp4Start)) {
                return mp4Start
            }
        }

        // 2) Google XMP metadata (buscar en los primeros 128 KB o en el archivo completo si es pequeño)
        val xmpScanLen = minOf(bytes.size, 128 * 1024)
        val headerText = String(bytes, 0, xmpScanLen, Charsets.ISO_8859_1)

        // 2a) Google XMP v1: GCamera:MicroVideoOffset
        MICRO_VIDEO_OFFSET_REGEX.find(headerText)?.let { match ->
            val offsetFromEnd = match.groupValues[1].toLongOrNull()
            if (offsetFromEnd != null && offsetFromEnd in MIN_MP4_REMAINING_BYTES.toLong() until bytes.size.toLong()) {
                val mp4Start = (bytes.size - offsetFromEnd).toInt()
                if (isValidFtypAt(bytes, mp4Start)) {
                    return mp4Start
                }
            }
        }

        // 2b) Google XMP v2: GCamera:MotionPhoto="1" + Container:Item con video/mp4 e Item:Length
        if (MOTION_PHOTO_V2_FLAG.containsMatchIn(headerText)) {
            for (itemMatch in ITEM_TAG_REGEX.findAll(headerText)) {
                val attrs = itemMatch.groupValues[1]
                if (ITEM_MIME_VIDEO_REGEX.containsMatchIn(attrs)) {
                    val lenMatch = ITEM_LENGTH_REGEX.find(attrs)
                    val length = lenMatch?.groupValues?.get(1)?.toLongOrNull()
                    if (length != null && length in MIN_MP4_REMAINING_BYTES.toLong() until bytes.size.toLong()) {
                        val mp4Start = (bytes.size - length).toInt()
                        if (isValidFtypAt(bytes, mp4Start)) {
                            return mp4Start
                        }
                    }
                }
            }
        }

        // 3) Fallback para JPEG (FF D8): escanear buscando firma "ftyp" con tamaño y brand válidos
        if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8) {
            var searchFrom = 16
            while (searchFrom < bytes.size - 12) {
                val ftypIdx = indexOfBytes(bytes, FTYP_MARKER, searchFrom)
                if (ftypIdx < 0) break
                val boxStart = ftypIdx - 4
                if (boxStart >= 16 && ftypIdx + 8 <= bytes.size) {
                    val boxSize = readBigEndianInt(bytes, boxStart)
                    val remaining = bytes.size - boxStart
                    if (boxSize in 16..128 && remaining >= MIN_MP4_REMAINING_BYTES) {
                        val brand = String(bytes, ftypIdx + 4, 4, Charsets.US_ASCII)
                        if (brand in KNOWN_BRANDS) {
                            return boxStart
                        }
                    }
                }
                searchFrom = ftypIdx + 4
            }
        }

        return null
    }

    suspend fun extractMotionVideo(context: Context, uri: Uri): File? = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > MAX_FILE_BYTES) return@runCatching null
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return@runCatching null

            val offset = findEmbeddedMp4Offset(bytes) ?: return@runCatching null
            if (offset < 0 || offset >= bytes.size) return@runCatching null

            val motionDir = File(context.cacheDir, MOTION_DIR_NAME).apply { mkdirs() }
            cleanupOldMotionFiles(motionDir)
            val outFile = File(motionDir, "motion_${System.currentTimeMillis()}.mp4")
            FileOutputStream(outFile).use { fos ->
                fos.write(bytes, offset, bytes.size - offset)
                fos.flush()
            }
            if (outFile.length() > MIN_MP4_REMAINING_BYTES) outFile else {
                outFile.delete()
                null
            }
        }.getOrNull()
    }

    suspend fun decodeMotionFrames(
        videoFile: File,
        photoCrop: PhotoCropRect = PhotoCropRect(),
        maxWidth: Int = 540,
        maxHeight: Int = 960
    ): MotionPhotoFrames? = withContext(Dispatchers.Default) {
        if (!videoFile.exists() || videoFile.length() <= 0L) return@withContext null
        val retriever = MediaMetadataRetriever()
        val decodedFrames = mutableListOf<Bitmap>()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(100L)
                ?: return@withContext null

            val frameCount = ((durationMs / 1000.0) * 12.0).toInt().coerceIn(8, 36)
            val stepMs = if (frameCount > 1) durationMs.toDouble() / (frameCount - 1).toDouble() else 0.0

            for (i in 0 until frameCount) {
                val timeUs = (i * stepMs * 1000.0).toLong().coerceIn(0L, durationMs * 1000L)
                val rawFrame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        maxWidth,
                        maxHeight
                    ) ?: retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        maxWidth,
                        maxHeight
                    )
                } else {
                    val full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (full != null && (full.width > maxWidth || full.height > maxHeight)) {
                        val ratio = maxOf(
                            full.width.toFloat() / maxWidth.toFloat(),
                            full.height.toFloat() / maxHeight.toFloat()
                        )
                        val scaled = Bitmap.createScaledBitmap(
                            full,
                            (full.width / ratio).toInt().coerceAtLeast(1),
                            (full.height / ratio).toInt().coerceAtLeast(1),
                            true
                        )
                        if (scaled !== full && !full.isRecycled) full.recycle()
                        scaled
                    } else {
                        full
                    }
                } ?: continue

                val cropped = PhotoCropUtils.applyCrop(rawFrame, photoCrop)
                if (cropped !== rawFrame && !rawFrame.isRecycled) {
                    rawFrame.recycle()
                }
                decodedFrames.add(cropped)
            }

            if (decodedFrames.isEmpty()) {
                null
            } else {
                MotionPhotoFrames(
                    videoFile = videoFile,
                    frames = decodedFrames,
                    durationMs = durationMs
                )
            }
        } catch (_: Throwable) {
            decodedFrames.forEach { if (!it.isRecycled) it.recycle() }
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun cleanupOldMotionFiles(dir: File) {
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".mp4")) {
                    file.delete()
                }
            }
        }
    }

    private fun isValidFtypAt(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 8 > bytes.size) return false
        return bytes[offset + 4] == FTYP_MARKER[0] &&
            bytes[offset + 5] == FTYP_MARKER[1] &&
            bytes[offset + 6] == FTYP_MARKER[2] &&
            bytes[offset + 7] == FTYP_MARKER[3]
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
        if (needle.isEmpty() || fromIndex < 0) return -1
        val limit = haystack.size - needle.size
        var i = fromIndex
        while (i <= limit) {
            var matched = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
            i++
        }
        return -1
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
