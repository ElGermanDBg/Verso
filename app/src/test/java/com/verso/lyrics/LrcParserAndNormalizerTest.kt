package com.verso.lyrics

import com.verso.lyrics.audio.AudioBeatAnalyzer
import com.verso.lyrics.audio.BeatEnvelope
import com.verso.lyrics.export.VideoExporter
import com.verso.lyrics.model.BrushStyle
import com.verso.lyrics.model.ExportQuality
import com.verso.lyrics.model.LrcParser
import com.verso.lyrics.model.LyricAlignment
import com.verso.lyrics.model.LyricAnimation
import com.verso.lyrics.model.LyricEffect
import com.verso.lyrics.model.LyricFont
import com.verso.lyrics.model.LyricLine
import com.verso.lyrics.model.LyricStyle
import com.verso.lyrics.model.LyricsNormalizer
import com.verso.lyrics.model.PhotoCropRect
import com.verso.lyrics.model.PhotoFilter
import com.verso.lyrics.model.SceneEffect
import com.verso.lyrics.model.SongBadgeStyle
import com.verso.lyrics.model.StoryAspectRatio
import com.verso.lyrics.model.activeLyricIndex
import com.verso.lyrics.model.computeLyricClipRange
import com.verso.lyrics.model.distributeUnsyncedLyrics
import com.verso.lyrics.model.formatLyricsAsLrc
import com.verso.lyrics.model.parseManualLyricsInput
import com.verso.lyrics.model.resolveClipLyricBounds
import com.verso.lyrics.render.PhotoCropUtils
import com.verso.lyrics.render.SubjectSegmenter
import com.verso.lyrics.ui.VERSO_PRESETS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrcParserAndNormalizerTest {

    @Test
    fun parseLrcAndFindActiveLine() {
        val lrc = """
            [00:10.50] Primera línea
            [00:15.00] Segunda línea
            [00:20.25] Tercera línea
        """.trimIndent()

        val lines = LrcParser.parse(lrc)
        assertEquals(3, lines.size)
        assertEquals(10_500L, lines[0].timeMs)
        assertEquals("Segunda línea", lines[1].text)

        assertEquals(-1, activeLyricIndex(lines, 5_000L))
        assertEquals(0, activeLyricIndex(lines, 12_000L))
        assertEquals(1, activeLyricIndex(lines, 15_000L))
        assertEquals(2, activeLyricIndex(lines, 25_000L))
    }

    @Test
    fun normalizeTitlePreservesVersionAndStripsPromoJunk() {
        val studio = LyricsNormalizer.normalizeTitle("01 - Mi Canción (Official Video)")
        assertEquals("Mi Canción", studio.cleanTitle)
        assertNull(studio.versionTag)

        val live = LyricsNormalizer.normalizeTitle("Mi Canción (En Vivo) [Audio Oficial]")
        assertEquals("Mi Canción", live.cleanTitle)
        assertEquals("live", live.versionTag)

        val digitsTitle = LyricsNormalizer.normalizeTitle("7-Eleven")
        assertEquals("7-Eleven", digitsTitle.cleanTitle)
    }

    @Test
    fun activeLyricIndexHandlesEmptyList() {
        assertEquals(-1, activeLyricIndex(emptyList<LyricLine>(), 1000L))
    }

    @Test
    fun storyStylesFontsAndAnimationsAreAvailable() {
        assertEquals(6, LyricFont.entries.size)
        assertEquals(13, LyricStyle.entries.size)
        assertEquals(6, LyricAnimation.entries.size)
        assertEquals(11, LyricEffect.entries.size)
        assertEquals(4, BrushStyle.entries.size)
        assertEquals(6, PhotoFilter.entries.size)
        assertEquals(3, LyricAlignment.entries.size)
        assertEquals(6, SceneEffect.entries.size)
    }

    @Test
    fun beatEnvelopeInterpolatesAndClampsCorrectly() {
        val env = BeatEnvelope(
            startMs = 1_000L,
            frameStepMs = 100L,
            levels = floatArrayOf(0.0f, 1.0f, 0.4f)
        )
        assertEquals(0.0f, env.pulseAt(500L), 0.001f)
        assertEquals(0.0f, env.pulseAt(1_000L), 0.001f)
        assertEquals(0.5f, env.pulseAt(1_050L), 0.001f)
        assertEquals(1.0f, env.pulseAt(1_100L), 0.001f)
        assertEquals(0.7f, env.pulseAt(1_150L), 0.001f)
        assertEquals(0.4f, env.pulseAt(1_500L), 0.001f)

        val empty = BeatEnvelope(startMs = 0L, frameStepMs = 33L, levels = FloatArray(0))
        assertEquals(0.0f, empty.pulseAt(100L), 0.001f)
    }

    @Test
    fun computeBeatLevelsDetectsPeakAndDecaysSmoothly() {
        val rms = FloatArray(30) { 0.05f }
        rms[12] = 0.85f // golpe de grave fuerte
        val levels = AudioBeatAnalyzer.computeBeatLevels(rms)
        assertEquals(30, levels.size)
        assertEquals(1.0f, levels[12], 0.05f)
        // Decaimiento suave inmediatamente después del golpe
        assert(levels[13] > levels[14] && levels[14] > 0.3f)
        // Silencio produce ceros
        val silent = AudioBeatAnalyzer.computeBeatLevels(FloatArray(10) { 0f })
        assertEquals(0.0f, silent.max(), 0.001f)
    }

    @Test
    fun smartBrushRespectsColorBoundariesAndRadius() {
        // Mismo color en el centro: agrega persona con alpha alto
        val sameColor = SubjectSegmenter.computeSmartBrushAlpha(
            oldAlpha = 0,
            dist = 2f,
            radius = 20f,
            colorDist = 5f,
            colorTolerance = 46f,
            addMode = true
        )
        assert(sameColor >= 240)

        // Color muy distinto (fondo) dentro del radio: no lo agrega
        val diffColor = SubjectSegmenter.computeSmartBrushAlpha(
            oldAlpha = 0,
            dist = 5f,
            radius = 20f,
            colorDist = 110f,
            colorTolerance = 46f,
            addMode = true
        )
        assertEquals(0, diffColor)

        // Modo borrar (- Fondo) con color similar: borra la máscara
        val eraseSimilar = SubjectSegmenter.computeSmartBrushAlpha(
            oldAlpha = 255,
            dist = 2f,
            radius = 20f,
            colorDist = 6f,
            colorTolerance = 46f,
            addMode = false
        )
        assert(eraseSimilar <= 15)

        // Fuera del radio: conserva el valor anterior
        val outside = SubjectSegmenter.computeSmartBrushAlpha(
            oldAlpha = 180,
            dist = 25f,
            radius = 20f,
            colorDist = 0f,
            colorTolerance = 46f,
            addMode = true
        )
        assertEquals(180, outside)
    }

    @Test
    fun versoPresetsAreWellFormed() {
        assertEquals(6, VERSO_PRESETS.size)
        val ids = VERSO_PRESETS.map { it.id }.toSet()
        assertEquals(VERSO_PRESETS.size, ids.size)
        VERSO_PRESETS.forEach { preset ->
            assert(preset.name.isNotBlank())
            assert(preset.tagline.isNotBlank())
            assert(preset.previewColors.size >= 2)
        }
    }

    @Test
    fun computeLyricClipRangeSelectsExactStartAndEndWithoutNextLineLeak() {
        val lines = listOf(
            LyricLine(10_000L, "Primera línea"),
            LyricLine(14_000L, "Segunda línea"),
            LyricLine(18_000L, "Tercera línea"),
            LyricLine(22_000L, "Cuarta línea")
        )

        val range = computeLyricClipRange(
            lines = lines,
            startIndex = 1,
            endIndex = 2,
            lyricsOffsetMs = 0,
            totalDurationMs = 60_000L
        )!!

        assertEquals(14_000L, range.startMs)
        assertEquals(21_880L, range.endMs)
        assertEquals(7_880L, range.durationMs)
        assertEquals(1, range.startIndex)
        assertEquals(2, range.endIndex)
        // Al final exacto del video, la línea activa sigue siendo la 2 y no salta a la 3
        assertEquals(2, activeLyricIndex(lines, range.endMs - 1L))

        val resolved = resolveClipLyricBounds(lines, range.startMs, range.durationMs, 0)!!
        assertEquals(1, resolved.startIndex)
        assertEquals(2, resolved.endIndex)
    }

    @Test
    fun computeLyricClipRangeHandlesSingleLineLastLineLargeGapAndOffset() {
        val lines = listOf(
            LyricLine(10_000L, "Verso A"),
            LyricLine(15_000L, "Verso B"),
            LyricLine(40_000L, "Verso C")
        )

        // Una sola línea (inicio == fin) con offset positivo (+500 ms adelanta la letra)
        val single = computeLyricClipRange(lines, startIndex = 0, endIndex = 0, lyricsOffsetMs = 500, totalDurationMs = 60_000L)!!
        assertEquals(9_500L, single.startMs)
        assertEquals(14_380L, single.endMs)
        val resolvedSingle = resolveClipLyricBounds(lines, single.startMs, single.durationMs, 500)!!
        assertEquals(0, resolvedSingle.startIndex)
        assertEquals(0, resolvedSingle.endIndex)

        // Salto instrumental grande (> 12s): limita la cola a +6s
        val bigGap = computeLyricClipRange(lines, startIndex = 0, endIndex = 1, lyricsOffsetMs = 0, totalDurationMs = 60_000L)!!
        assertEquals(10_000L, bigGap.startMs)
        assertEquals(21_000L, bigGap.endMs)

        // Última línea de la canción: añade 4.5s acotado a la duración total
        val lastLine = computeLyricClipRange(lines, startIndex = 2, endIndex = 2, lyricsOffsetMs = 0, totalDurationMs = 43_000L)!!
        assertEquals(40_000L, lastLine.startMs)
        assertEquals(43_000L, lastLine.endMs)
        assertEquals(3_000L, lastLine.durationMs)
    }

    @Test
    fun distributeUnsyncedLyricsSpreadsLinesEvenly() {
        assertEquals(0, distributeUnsyncedLyrics(emptyList(), 5_000L, 15_000L).size)

        val single = distributeUnsyncedLyrics(listOf(LyricLine(0L, "Única")), 5_000L, 15_000L)
        assertEquals(1, single.size)
        assertEquals(5_000L, single[0].timeMs)

        val multi = distributeUnsyncedLyrics(
            listOf(LyricLine(0L, "A"), LyricLine(0L, "B"), LyricLine(0L, "C")),
            startMs = 10_000L,
            durationMs = 15_000L
        )
        assertEquals(listOf(10_000L, 15_000L, 20_000L), multi.map { it.timeMs })
    }

    @Test
    fun formatAndParseManualLyricsRoundTrip() {
        val synced = listOf(LyricLine(12_340L, "Hola mundo"), LyricLine(65_000L, "Adiós"))
        val lrcText = formatLyricsAsLrc(synced, synced = true)
        val (parsedSynced, isSynced) = parseManualLyricsInput(lrcText)
        assertEquals(true, isSynced)
        assertEquals(2, parsedSynced.size)
        assertEquals(12_340L, parsedSynced[0].timeMs)
        assertEquals("Adiós", parsedSynced[1].text)

        val (parsedPlain, isPlainSynced) = parseManualLyricsInput("Verso uno\n\nVerso dos")
        assertEquals(false, isPlainSynced)
        assertEquals(2, parsedPlain.size)
        assertEquals("Verso uno", parsedPlain[0].text)
        assertEquals(0L, parsedPlain[1].timeMs)
    }

    @Test
    fun storyAspectRatioAndExportEnumsAreValid() {
        assertEquals(3, StoryAspectRatio.entries.size)
        assertEquals(2, ExportQuality.entries.size)
        assertEquals(3, SongBadgeStyle.entries.size)
        StoryAspectRatio.entries.forEach { ratio ->
            assertEquals(0, ratio.widthHigh % 8)
            assertEquals(0, ratio.heightHigh % 8)
            assertEquals(0, ratio.widthFast % 8)
            assertEquals(0, ratio.heightFast % 8)
        }
    }

    @Test
    fun computeAudioFadeGainRampsInAndOutSmoothly() {
        val startUs = 10_000_000L
        val endUs = 25_000_000L
        assertEquals(0.0f, VideoExporter.computeAudioFadeGain(startUs, startUs, endUs), 0.001f)
        assertEquals(0.5f, VideoExporter.computeAudioFadeGain(startUs + 175_000L, startUs, endUs), 0.02f)
        assertEquals(1.0f, VideoExporter.computeAudioFadeGain(startUs + 5_000_000L, startUs, endUs), 0.001f)
        assertEquals(0.5f, VideoExporter.computeAudioFadeGain(endUs - 300_000L, startUs, endUs), 0.02f)
        assertEquals(0.0f, VideoExporter.computeAudioFadeGain(endUs, startUs, endUs), 0.001f)
    }

    @Test
    fun photoCropRectSanitizesBoundsAndRotation() {
        assertEquals(true, PhotoCropRect().isDefault)
        assertEquals(false, PhotoCropRect(left = 0.1f).isDefault)
        assertEquals(false, PhotoCropRect(rotationDeg = 90).isDefault)
        assertEquals(false, PhotoCropRect(flipHorizontal = true).isDefault)

        val sanitized = PhotoCropUtils.sanitizeCropRect(
            PhotoCropRect(left = -0.2f, top = 0.95f, right = 0.01f, bottom = 1.4f, rotationDeg = 450, flipHorizontal = true)
        )
        assertEquals(0f, sanitized.left, 0.001f)
        assertEquals(0.9f, sanitized.top, 0.001f)
        assertEquals(0.1f, sanitized.right, 0.001f)
        assertEquals(1.0f, sanitized.bottom, 0.001f)
        assertEquals(90, sanitized.rotationDeg)
        assertEquals(true, sanitized.flipHorizontal)
    }
}
