package com.verso.lyrics.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import androidx.core.content.FileProvider
import com.verso.lyrics.audio.AudioBeatAnalyzer
import com.verso.lyrics.audio.BeatEnvelope
import com.verso.lyrics.model.ExportQuality
import com.verso.lyrics.model.LyricLine
import com.verso.lyrics.model.MAX_CLIP_DURATION_MS
import com.verso.lyrics.model.MIN_CLIP_DURATION_MS
import com.verso.lyrics.model.StoryAspectRatio
import com.verso.lyrics.model.StoryConfig
import com.verso.lyrics.render.LyricFrameRenderer
import com.verso.lyrics.render.MotionPhotoFrames
import com.verso.lyrics.render.PhotoCropUtils
import com.verso.lyrics.render.SubjectSegmenter
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class ExportResult(
    val galleryUri: Uri?,
    val shareUri: Uri,
    val file: File,
    val isImage: Boolean = false
)

/**
 * Exporta una historia musical (foto + letras sincronizadas + fragmento de audio) a MP4
 * utilizando codificación por hardware nativa (MediaCodec + MediaExtractor + MediaMuxer).
 */
class VideoExporter(private val context: Context) {

    suspend fun exportStory(
        config: StoryConfig,
        lines: List<LyricLine>,
        foregroundBitmap: Bitmap? = null,
        beatEnvelope: BeatEnvelope? = null,
        motionFrames: MotionPhotoFrames? = null,
        onProgress: (Float) -> Unit
    ): ExportResult = withContext(Dispatchers.Default) {
        val track = config.track ?: error("Selecciona una canción primero")
        val clipStartMs = config.clipStartMs.coerceAtLeast(0L)
        val maxDur = if (track.durationMs > clipStartMs) {
            (track.durationMs - clipStartMs).coerceAtMost(MAX_CLIP_DURATION_MS)
        } else {
            MAX_CLIP_DURATION_MS
        }
        val minDur = MIN_CLIP_DURATION_MS.coerceAtMost(maxDur.coerceAtLeast(1L))
        val clipDurationMs = config.clipDurationMs.coerceIn(minDur, maxDur.coerceAtLeast(minDur))
        val resolvedBeatEnvelope = if (config.beatPulseEnabled) {
            beatEnvelope ?: AudioBeatAnalyzer.analyzeClip(context, track.contentUri, clipStartMs, clipDurationMs)
        } else {
            null
        }
        val rawPhotoBitmap = config.photoUri?.let { loadBitmap(it, 1080, 1920) }
        val photoBitmap = rawPhotoBitmap?.let { raw ->
            val cropped = PhotoCropUtils.applyCrop(raw, config.photoCrop)
            if (cropped !== raw && !raw.isRecycled) raw.recycle()
            cropped
        }
        val albumArtBitmap = loadBitmap(track.albumArtUri, 256, 256)
        var createdLocalForeground = false
        val resolvedForeground: Bitmap? = when {
            !config.lyricsBehindSubject -> null
            foregroundBitmap != null && !foregroundBitmap.isRecycled -> foregroundBitmap
            photoBitmap != null -> {
                createdLocalForeground = true
                SubjectSegmenter.extractForeground(photoBitmap)
            }
            else -> null
        }

        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        cleanupOldExports(exportsDir)
        val outFile = File(exportsDir, "verso_${System.currentTimeMillis()}.mp4")

        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val (width, height, videoEncoder, inputSurface) = createVideoEncoder(config.aspectRatio, config.exportQuality)
            val activeMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer

            val audioSession = prepareAudioPipeline(track.contentUri, clipStartMs)
            val videoTrackHolder = IntArray(1) { -1 }
            val audioTrackHolder = IntArray(1) { -1 }

            val totalFrames = ((clipDurationMs / 1000.0) * FPS).toInt().coerceAtLeast(1)
            val frameDurationUs = 1_000_000L / FPS
            val videoBufferInfo = MediaCodec.BufferInfo()
            var encodedVideoFrames = 0L

            val pendingAudioSamples = mutableListOf<Pair<ByteArray, MediaCodec.BufferInfo>>()
            val pendingVideoSamples = mutableListOf<Pair<ByteArray, MediaCodec.BufferInfo>>()

            fun tryStartMuxerAndFlushPending() {
                if (muxerStarted) return
                val videoReady = videoTrackHolder[0] >= 0
                val audioReady = audioSession == null || audioTrackHolder[0] >= 0
                if (videoReady && audioReady) {
                    activeMuxer.start()
                    muxerStarted = true
                    for ((bytes, info) in pendingVideoSamples) {
                        activeMuxer.writeSampleData(videoTrackHolder[0], ByteBuffer.wrap(bytes), info)
                    }
                    pendingVideoSamples.clear()
                    for ((bytes, info) in pendingAudioSamples) {
                        activeMuxer.writeSampleData(audioTrackHolder[0], ByteBuffer.wrap(bytes), info)
                    }
                    pendingAudioSamples.clear()
                }
            }

            // 1) Transcodificar tramo de audio a AAC PRIMERO (0% .. 30%) para evitar
            // acumular ~120 MB de frames H.264 en RAM esperando la pista de audio.
            if (audioSession != null) {
                transcodeAudioToMuxer(
                    session = audioSession,
                    clipStartMs = clipStartMs,
                    clipDurationMs = clipDurationMs,
                    muxer = activeMuxer,
                    audioTrackHolder = audioTrackHolder,
                    isMuxerStarted = { muxerStarted },
                    onFormatReady = { tryStartMuxerAndFlushPending() },
                    onPendingSample = { bytes, info -> pendingAudioSamples.add(bytes to info) },
                    onProgress = { p -> onProgress(p * 0.30f) },
                    checkActive = { ensureActive() }
                )
            }

            fun drainVideoBuffered(endOfStream: Boolean) {
                if (endOfStream) videoEncoder.signalEndOfInputStream()
                while (true) {
                    val outIdx = videoEncoder.dequeueOutputBuffer(videoBufferInfo, if (endOfStream) 10_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (videoTrackHolder[0] < 0) {
                                videoTrackHolder[0] = activeMuxer.addTrack(videoEncoder.outputFormat)
                                tryStartMuxerAndFlushPending()
                            }
                        }
                        outIdx >= 0 -> {
                            val encoded = videoEncoder.getOutputBuffer(outIdx)
                            if (encoded != null && (videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && videoBufferInfo.size > 0) {
                                val normalizedPtsUs = encodedVideoFrames * frameDurationUs
                                encodedVideoFrames++
                                encoded.position(videoBufferInfo.offset)
                                encoded.limit(videoBufferInfo.offset + videoBufferInfo.size)
                                if (muxerStarted) {
                                    val normalizedInfo = MediaCodec.BufferInfo().apply {
                                        set(videoBufferInfo.offset, videoBufferInfo.size, normalizedPtsUs, videoBufferInfo.flags)
                                    }
                                    activeMuxer.writeSampleData(videoTrackHolder[0], encoded, normalizedInfo)
                                } else {
                                    val copy = ByteArray(videoBufferInfo.size)
                                    encoded.get(copy)
                                    val infoCopy = MediaCodec.BufferInfo().apply {
                                        set(0, videoBufferInfo.size, normalizedPtsUs, videoBufferInfo.flags)
                                    }
                                    pendingVideoSamples.add(copy to infoCopy)
                                }
                            }
                            videoEncoder.releaseOutputBuffer(outIdx, false)
                            if ((videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            // 2) Codificar todos los frames de video (30% .. 95%)
            try {
                for (frameIdx in 0 until totalFrames) {
                    ensureActive()
                    val relMs = (frameIdx * 1000L) / FPS
                    val trackPosMs = clipStartMs + relMs
                    val framePhoto = if (config.motionPhotoEnabled && motionFrames != null) {
                        motionFrames.frameAt(relMs) ?: photoBitmap
                    } else {
                        photoBitmap
                    }

                    val canvas = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        inputSurface.lockHardwareCanvas()
                    } else {
                        inputSurface.lockCanvas(null)
                    }
                    try {
                        val pulse = resolvedBeatEnvelope?.pulseAt(trackPosMs) ?: 0f
                        val progressFrac = if (totalFrames > 1) frameIdx.toFloat() / (totalFrames - 1) else 0f
                        LyricFrameRenderer.drawFrame(
                            context = context,
                            canvas = canvas,
                            width = width,
                            height = height,
                            config = config,
                            lines = lines,
                            positionMs = trackPosMs,
                            photoBitmap = framePhoto,
                            albumArtBitmap = albumArtBitmap,
                            foregroundBitmap = resolvedForeground,
                            showCenterGuides = false,
                            beatPulse = pulse,
                            clipProgress = progressFrac,
                            showEmptyHint = false
                        )
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }

                    drainVideoBuffered(false)
                    onProgress(0.30f + (frameIdx + 1).toFloat() / totalFrames * 0.65f)
                }
                drainVideoBuffered(true)
            } finally {
                runCatching { videoEncoder.stop() }
                runCatching { videoEncoder.release() }
                runCatching { inputSurface.release() }
            }

            if (!muxerStarted) {
                tryStartMuxerAndFlushPending()
            }

            if (muxerStarted) {
                muxer.stop()
            }
            muxer.release()
            muxer = null

            if (!muxerStarted || !outFile.exists() || outFile.length() <= 0L) {
                throw IllegalStateException("No se pudo generar el archivo de video.")
            }

            onProgress(0.97f)
            val galleryUri = saveVideoToGallery(outFile)
            val shareUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            onProgress(1f)
            ExportResult(galleryUri = galleryUri, shareUri = shareUri, file = outFile)
        } catch (t: Throwable) {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { outFile.delete() }
            throw t
        } finally {
            photoBitmap?.recycle()
            albumArtBitmap?.recycle()
            if (createdLocalForeground) resolvedForeground?.recycle()
        }
    }

    suspend fun exportSnapshot(
        config: StoryConfig,
        lines: List<LyricLine>,
        positionMs: Long,
        foregroundBitmap: Bitmap? = null,
        beatEnvelope: BeatEnvelope? = null,
        motionFrames: MotionPhotoFrames? = null
    ): ExportResult = withContext(Dispatchers.Default) {
        val (width, height) = when (config.exportQuality) {
            ExportQuality.HIGH -> config.aspectRatio.widthHigh to config.aspectRatio.heightHigh
            ExportQuality.FAST -> config.aspectRatio.widthFast to config.aspectRatio.heightFast
        }
        val rawPhotoBitmap = config.photoUri?.let { loadBitmap(it, 1080, 1920) }
        val photoBitmap = rawPhotoBitmap?.let { raw ->
            val cropped = PhotoCropUtils.applyCrop(raw, config.photoCrop)
            if (cropped !== raw && !raw.isRecycled) raw.recycle()
            cropped
        }
        val albumArtBitmap = config.track?.let { loadBitmap(it.albumArtUri, 256, 256) }
        var createdLocalForeground = false
        val resolvedForeground: Bitmap? = when {
            !config.lyricsBehindSubject -> null
            foregroundBitmap != null && !foregroundBitmap.isRecycled -> foregroundBitmap
            photoBitmap != null -> {
                createdLocalForeground = true
                SubjectSegmenter.extractForeground(photoBitmap)
            }
            else -> null
        }

        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        cleanupOldExports(exportsDir)
        val outFile = File(exportsDir, "verso_${System.currentTimeMillis()}.png")

        val frameBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frameBitmap)
            val pulse = if (config.beatPulseEnabled) beatEnvelope?.pulseAt(positionMs) ?: 0f else 0f
            val clipDur = config.clipDurationMs.coerceAtLeast(1L)
            val clipProgress = ((positionMs - config.clipStartMs).toFloat() / clipDur.toFloat()).coerceIn(0f, 1f)
            val framePhoto = if (config.motionPhotoEnabled && motionFrames != null) {
                motionFrames.frameAt((positionMs - config.clipStartMs).coerceAtLeast(0L)) ?: photoBitmap
            } else {
                photoBitmap
            }
            LyricFrameRenderer.drawFrame(
                context = context,
                canvas = canvas,
                width = width,
                height = height,
                config = config,
                lines = lines,
                positionMs = positionMs,
                photoBitmap = framePhoto,
                albumArtBitmap = albumArtBitmap,
                foregroundBitmap = resolvedForeground,
                showCenterGuides = false,
                beatPulse = pulse,
                clipProgress = clipProgress,
                showEmptyHint = false
            )
            FileOutputStream(outFile).use { fos ->
                frameBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            val galleryUri = saveImageToGallery(outFile)
            val shareUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            ExportResult(galleryUri = galleryUri, shareUri = shareUri, file = outFile, isImage = true)
        } catch (t: Throwable) {
            runCatching { outFile.delete() }
            throw t
        } finally {
            frameBitmap.recycle()
            photoBitmap?.recycle()
            albumArtBitmap?.recycle()
            if (createdLocalForeground) resolvedForeground?.recycle()
        }
    }

    private fun cleanupOldExports(exportsDir: File) {
        runCatching {
            exportsDir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name.endsWith(".mp4") || file.name.endsWith(".png"))) {
                    file.delete()
                }
            }
        }
    }

    private data class VideoEncoderBundle(
        val width: Int,
        val height: Int,
        val encoder: MediaCodec,
        val surface: Surface
    )

    private fun createVideoEncoder(
        aspectRatio: StoryAspectRatio,
        quality: ExportQuality
    ): VideoEncoderBundle {
        val resolutions = when (quality) {
            ExportQuality.HIGH -> listOf(
                aspectRatio.widthHigh to aspectRatio.heightHigh,
                aspectRatio.widthFast to aspectRatio.heightFast
            )
            ExportQuality.FAST -> listOf(
                aspectRatio.widthFast to aspectRatio.heightFast
            )
        }
        var lastError: Throwable? = null
        for ((w, h) in resolutions) {
            try {
                val areaRatio = (w * h).toFloat() / (1080f * 1920f)
                val bitRate = (8_000_000f * areaRatio).toInt().coerceIn(3_000_000, 8_500_000)
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = encoder.createInputSurface()
                encoder.start()
                return VideoEncoderBundle(w, h, encoder, surface)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw IllegalStateException("No se pudo inicializar el codificador de video H.264", lastError)
    }

    private data class AudioSession(
        val extractor: MediaExtractor,
        val trackIndex: Int,
        val inputFormat: MediaFormat,
        val decoder: MediaCodec
    )

    private fun prepareAudioPipeline(uri: Uri, clipStartMs: Long): AudioSession? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            var audioIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    format = fmt
                    break
                }
            }
            if (audioIdx < 0 || format == null) {
                extractor.release()
                return null
            }
            extractor.selectTrack(audioIdx)
            extractor.seekTo(clipStartMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()
            AudioSession(extractor, audioIdx, format, decoder)
        } catch (_: Throwable) {
            runCatching { extractor.release() }
            null
        }
    }

    private fun transcodeAudioToMuxer(
        session: AudioSession,
        clipStartMs: Long,
        clipDurationMs: Long,
        muxer: MediaMuxer,
        audioTrackHolder: IntArray,
        isMuxerStarted: () -> Boolean,
        onFormatReady: () -> Unit,
        onPendingSample: (ByteArray, MediaCodec.BufferInfo) -> Unit,
        onProgress: (Float) -> Unit,
        checkActive: () -> Unit
    ) {
        var sampleRate = if (session.inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            session.inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
            44100
        }
        val rawChannels = if (session.inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            session.inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            2
        }
        val channels = rawChannels.coerceIn(1, 2)
        var decodedChannels = rawChannels.coerceAtLeast(1)

        val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val clipStartUs = clipStartMs * 1000L
        val clipEndUs = (clipStartMs + clipDurationMs) * 1000L

        val decInfo = MediaCodec.BufferInfo()
        val encInfo = MediaCodec.BufferInfo()
        var extractorDone = false
        var decoderDone = false
        var encoderEosQueued = false
        var encoderDone = false
        var pcmPtsUs = 0L

        fun drainAudioEncoder() {
            while (true) {
                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 2_000L)
                when {
                    encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (audioTrackHolder[0] < 0) {
                            audioTrackHolder[0] = muxer.addTrack(encoder.outputFormat)
                            onFormatReady()
                        }
                    }
                    encOutIdx >= 0 -> {
                        val encBuf = encoder.getOutputBuffer(encOutIdx)
                        if (encBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0) {
                            encBuf.position(encInfo.offset)
                            encBuf.limit(encInfo.offset + encInfo.size)
                            if (isMuxerStarted()) {
                                muxer.writeSampleData(audioTrackHolder[0], encBuf, encInfo)
                            } else {
                                val copy = ByteArray(encInfo.size)
                                encBuf.get(copy)
                                val infoCopy = MediaCodec.BufferInfo().apply {
                                    set(0, encInfo.size, encInfo.presentationTimeUs, encInfo.flags)
                                }
                                onPendingSample(copy, infoCopy)
                            }
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true
                            break
                        }
                    }
                }
            }
        }

        try {
            while (!encoderDone) {
                checkActive()

                if (!extractorDone) {
                    val inIdx = session.decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val buf = session.decoder.getInputBuffer(inIdx)!!
                        val sampleSize = session.extractor.readSampleData(buf, 0)
                        val sampleTime = session.extractor.sampleTime
                        if (sampleSize < 0 || sampleTime > clipEndUs + 200_000L) {
                            session.decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            session.decoder.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, 0)
                            session.extractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = session.decoder.dequeueOutputBuffer(decInfo, 5_000L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val fmt = session.decoder.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            decodedChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                    } else if (outIdx >= 0) {
                        val decBuf = session.decoder.getOutputBuffer(outIdx)
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                        if (decBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= clipStartUs - 50_000L) {
                            val relPtsUs = (decInfo.presentationTimeUs - clipStartUs).coerceAtLeast(pcmPtsUs)
                            val pcmBytes = ByteArray(decInfo.size)
                            decBuf.position(decInfo.offset)
                            decBuf.get(pcmBytes)

                            // Fade-in suave al inicio (350ms) y fade-out al final (600ms)
                            val fadeGain = computeAudioFadeGain(
                                ptsUs = decInfo.presentationTimeUs,
                                clipStartUs = clipStartUs,
                                clipEndUs = clipEndUs
                            )
                            if (fadeGain < 0.999f) {
                                applyGainPcm16(pcmBytes, fadeGain)
                            }

                            var offset = 0
                            var chunkPtsUs = relPtsUs
                            while (offset < pcmBytes.size) {
                                checkActive()
                                val encInIdx = encoder.dequeueInputBuffer(5_000L)
                                if (encInIdx >= 0) {
                                    val encBuf = encoder.getInputBuffer(encInIdx)!!
                                    encBuf.clear()
                                    val chunk = minOf(encBuf.remaining(), pcmBytes.size - offset)
                                    encBuf.put(pcmBytes, offset, chunk)
                                    val chunkDurationUs = (chunk.toLong() * 1_000_000L) /
                                        (sampleRate.coerceAtLeast(1) * decodedChannels.coerceAtLeast(1) * 2L)
                                    encoder.queueInputBuffer(encInIdx, 0, chunk, chunkPtsUs, 0)
                                    chunkPtsUs += chunkDurationUs
                                    pcmPtsUs = chunkPtsUs
                                    offset += chunk
                                } else {
                                    // Drenar encoder para evitar deadlock cuando los buffers de entrada están llenos
                                    drainAudioEncoder()
                                }
                            }
                            onProgress((pcmPtsUs.toFloat() / (clipDurationMs * 1000f)).coerceIn(0f, 1f))
                        }

                        session.decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos || decInfo.presentationTimeUs >= clipEndUs) {
                            decoderDone = true
                        }
                    }
                }

                if (decoderDone && !encoderEosQueued) {
                    val encInIdx = encoder.dequeueInputBuffer(5_000L)
                    if (encInIdx >= 0) {
                        encoder.queueInputBuffer(encInIdx, 0, 0, pcmPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderEosQueued = true
                    }
                }

                drainAudioEncoder()
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { session.decoder.stop() }
            runCatching { session.decoder.release() }
            runCatching { session.extractor.release() }
        }
    }

    private fun applyGainPcm16(pcmBytes: ByteArray, gain: Float) {
        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = pcmBytes.size / 2
        for (i in 0 until count) {
            val sample = bb.getShort(i * 2)
            val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            bb.putShort(i * 2, scaled)
        }
    }

    private fun saveVideoToGallery(sourceFile: File): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Verso")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
        resolver.openOutputStream(uri)?.use { out ->
            sourceFile.inputStream().use { input -> input.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        }
        uri
    }.getOrNull()

    private fun saveImageToGallery(sourceFile: File): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Verso")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
        resolver.openOutputStream(uri)?.use { out ->
            sourceFile.inputStream().use { input -> input.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        }
        uri
    }.getOrNull()

    private fun loadBitmap(uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w > reqWidth || h > reqHeight) {
                    val ratio = maxOf(w.toFloat() / reqWidth, h.toFloat() / reqHeight)
                    decoder.setTargetSize((w / ratio).toInt().coerceAtLeast(1), (h / ratio).toInt().coerceAtLeast(1))
                }
            }
        } else {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (opts.outWidth / sample > reqWidth * 2 || opts.outHeight / sample > reqHeight * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        }
    }.getOrNull()

    internal companion object {
        const val FPS = 30

        internal fun computeAudioFadeGain(
            ptsUs: Long,
            clipStartUs: Long,
            clipEndUs: Long,
            fadeInUs: Long = 350_000L,
            fadeOutUs: Long = 600_000L
        ): Float {
            if (clipEndUs <= clipStartUs) return 1f
            val inGain = if (fadeInUs > 0L) {
                ((ptsUs - clipStartUs).toFloat() / fadeInUs.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            val outGain = if (fadeOutUs > 0L) {
                ((clipEndUs - ptsUs).toFloat() / fadeOutUs.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            return minOf(inGain, outGain)
        }
    }
}
