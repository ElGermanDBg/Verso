package com.verso.lyrics.model

/** Línea individual de letra asociada a una marca de tiempo (0 si no está sincronizada). */
data class LyricLine(
    val timeMs: Long,
    val text: String
)

/** Resultado resuelto para una pista, sincronizada (LRC) o texto plano. */
data class LyricsResult(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val source: String
)

/** Estado de UI para las letras cargadas. */
sealed interface LyricsState {
    data object Idle : LyricsState
    data object Loading : LyricsState
    data class Available(
        val lines: List<LyricLine>,
        val synced: Boolean,
        val source: String
    ) : LyricsState
    data object NotFound : LyricsState
    data object Error : LyricsState
}

/** Resultado de búsqueda de letras diferenciando NotFound de errores transitorios. */
sealed interface LyricsFetchResult {
    data class Found(
        val lines: List<LyricLine>,
        val synced: Boolean,
        val source: String
    ) : LyricsFetchResult

    data object NotFound : LyricsFetchResult

    data class Error(
        val retryable: Boolean = true,
        val isRateLimited: Boolean = false,
        val retryAfterMs: Long? = null,
        val httpCode: Int? = null
    ) : LyricsFetchResult
}

/** Candidato devuelto por LRCLIB para selección manual. */
data class LyricsCandidate(
    val id: Long,
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val durationSec: Int,
    val synced: Boolean,
    val lines: List<LyricLine>,
    val previewText: String,
    val score: Float
)

/** Duración mínima y máxima permitida para el tramo del video. */
const val MIN_CLIP_DURATION_MS = 2_000L
const val MAX_CLIP_DURATION_MS = 120_000L

/** Rango calculado a partir de una línea inicial y una línea final. */
data class LyricClipRange(
    val startMs: Long,
    val durationMs: Long,
    val endMs: Long,
    val startIndex: Int,
    val endIndex: Int
)

/** Índices de la primera y última línea visibles dentro de un tramo de video. */
data class ClipLyricBounds(
    val startIndex: Int,
    val endIndex: Int
)

/** Búsqueda binaria del índice de la línea activa para [positionMs]. */
fun activeLyricIndex(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var low = 0
    var high = lines.size - 1
    var result = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (lines[mid].timeMs <= positionMs) {
            result = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return result
}

/**
 * Calcula el rango exacto `[startMs, endMs]` para que el video empiece en [startIndex]
 * y termine justo al concluir la línea [endIndex] sin saltar a la siguiente.
 */
fun computeLyricClipRange(
    lines: List<LyricLine>,
    startIndex: Int,
    endIndex: Int,
    lyricsOffsetMs: Int,
    totalDurationMs: Long
): LyricClipRange? {
    if (lines.isEmpty() || totalDurationMs <= 0L) return null
    val safeStartIdx = startIndex.coerceIn(0, lines.lastIndex)
    val safeEndIdx = endIndex.coerceIn(safeStartIdx, lines.lastIndex)

    val startMs = (lines[safeStartIdx].timeMs - lyricsOffsetMs).coerceIn(0L, totalDurationMs)
    val endLineStartMs = (lines[safeEndIdx].timeMs - lyricsOffsetMs).coerceIn(startMs, totalDurationMs)

    val rawEndMs = if (safeEndIdx + 1 < lines.size) {
        val nextLineStartMs = (lines[safeEndIdx + 1].timeMs - lyricsOffsetMs)
            .coerceIn(endLineStartMs, totalDurationMs)
        val lineSpan = nextLineStartMs - endLineStartMs
        when {
            lineSpan > 12_000L -> (endLineStartMs + 6_000L).coerceAtMost(totalDurationMs)
            lineSpan > 200L -> nextLineStartMs - 120L
            else -> nextLineStartMs
        }
    } else {
        (endLineStartMs + 4_500L).coerceAtMost(totalDurationMs)
    }

    val maxAllowedEndMs = (startMs + MAX_CLIP_DURATION_MS).coerceAtMost(totalDurationMs)
    val minAllowedEndMs = (startMs + MIN_CLIP_DURATION_MS).coerceAtMost(totalDurationMs)
    val finalEndMs = rawEndMs.coerceIn(minAllowedEndMs, maxAllowedEndMs.coerceAtLeast(minAllowedEndMs))
    val durationMs = (finalEndMs - startMs).coerceAtLeast(1L)

    return LyricClipRange(
        startMs = startMs,
        durationMs = durationMs,
        endMs = finalEndMs,
        startIndex = safeStartIdx,
        endIndex = safeEndIdx
    )
}

/**
 * Resuelve los índices de la primera y última línea de letra que aparecen en el tramo
 * `[clipStartMs, clipStartMs + clipDurationMs)`.
 */
fun resolveClipLyricBounds(
    lines: List<LyricLine>,
    clipStartMs: Long,
    clipDurationMs: Long,
    lyricsOffsetMs: Int
): ClipLyricBounds? {
    if (lines.isEmpty()) return null
    val clipEndMs = clipStartMs + clipDurationMs.coerceAtLeast(1L)

    var startIdx = activeLyricIndex(lines, (clipStartMs + lyricsOffsetMs).coerceAtLeast(0L))
    if (startIdx < 0) {
        val firstInWindow = lines.indexOfFirst { line ->
            val effectiveStart = (line.timeMs - lyricsOffsetMs).coerceAtLeast(0L)
            effectiveStart in clipStartMs until clipEndMs
        }
        startIdx = if (firstInWindow >= 0) firstInWindow else 0
    }

    var endIdx = activeLyricIndex(lines, ((clipEndMs - 1L) + lyricsOffsetMs).coerceAtLeast(0L))
    if (endIdx < startIdx) {
        endIdx = startIdx
    }

    return ClipLyricBounds(
        startIndex = startIdx.coerceIn(0, lines.lastIndex),
        endIndex = endIdx.coerceIn(0, lines.lastIndex)
    )
}

/** Parser para formato LRC: `[mm:ss.xx] línea` (múltiples tags, offset y marcas de pausa). */
object LrcParser {

    private val TIME_TAG = Regex("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val OFFSET_TAG = Regex("\\[offset:\\s*([+-]?\\d+)\\]", RegexOption.IGNORE_CASE)
    private val ENHANCED_TAG = Regex("<\\d{1,2}:\\d{1,2}(?:[.:]\\d{1,3})?>")
    private val WHITESPACE = Regex("\\s+")

    fun parse(lrc: String): List<LyricLine> {
        val result = mutableListOf<LyricLine>()

        var fileOffsetMs = 0L
        lrc.lineSequence().forEach { rawLine ->
            OFFSET_TAG.find(rawLine)?.let { match ->
                fileOffsetMs = match.groupValues[1].toLongOrNull() ?: 0L
            }
        }

        lrc.lineSequence().forEach { rawLine ->
            val tags = TIME_TAG.findAll(rawLine).toList()
            if (tags.isEmpty()) return@forEach

            val lastTagEnd = tags.last().range.last + 1
            val text = if (lastTagEnd < rawLine.length) {
                rawLine.substring(lastTagEnd)
                    .replace(ENHANCED_TAG, "")
                    .replace(WHITESPACE, " ")
                    .trim()
            } else {
                ""
            }

            if (text.isEmpty()) return@forEach

            tags.forEach { tag ->
                val minutes = tag.groupValues[1].toLongOrNull() ?: 0L
                val seconds = tag.groupValues[2].toLongOrNull() ?: 0L
                val fraction = tag.groupValues[3]
                val millis = when (fraction.length) {
                    0 -> 0L
                    1 -> fraction.toLong() * 100
                    2 -> fraction.toLong() * 10
                    else -> fraction.take(3).toLong()
                }
                val time = (minutes * 60_000 + seconds * 1_000 + millis - fileOffsetMs).coerceAtLeast(0L)
                result.add(LyricLine(timeMs = time, text = text))
            }
        }

        return result.sortedBy { it.timeMs }
    }
}

/**
 * Distribuye uniformemente líneas de letra sin marcas de tiempo dentro del tramo `[startMs, startMs + durationMs)`.
 */
fun distributeUnsyncedLyrics(
    lines: List<LyricLine>,
    startMs: Long,
    durationMs: Long
): List<LyricLine> {
    if (lines.isEmpty()) return emptyList()
    if (lines.size == 1) return listOf(lines[0].copy(timeMs = startMs.coerceAtLeast(0L)))
    val safeStart = startMs.coerceAtLeast(0L)
    val stepMs = (durationMs.coerceAtLeast(1_000L)) / lines.size.toLong()
    return lines.mapIndexed { idx, line ->
        line.copy(timeMs = safeStart + idx * stepMs)
    }
}

/** Formatea una lista de versos como LRC (`[mm:ss.xx] texto`) o texto plano si no está sincronizada. */
fun formatLyricsAsLrc(lines: List<LyricLine>, synced: Boolean): String {
    if (lines.isEmpty()) return ""
    if (!synced) return lines.joinToString("\n") { it.text }
    return lines.joinToString("\n") { line ->
        val safeMs = line.timeMs.coerceAtLeast(0L)
        val minutes = safeMs / 60_000L
        val seconds = (safeMs % 60_000L) / 1_000L
        val centis = (safeMs % 1_000L) / 10L
        "[%02d:%02d.%02d] %s".format(java.util.Locale.US, minutes, seconds, centis, line.text)
    }
}

/**
 * Parsea la entrada manual del usuario: si contiene etiquetas LRC válidas las usa como sincronizada;
 * en caso contrario la divide en versos de texto plano.
 */
fun parseManualLyricsInput(
    rawText: String,
    @Suppress("UNUSED_PARAMETER") clipStartMs: Long = 0L,
    @Suppress("UNUSED_PARAMETER") clipDurationMs: Long = 15_000L
): Pair<List<LyricLine>, Boolean> {
    val parsedLrc = LrcParser.parse(rawText)
    if (parsedLrc.isNotEmpty()) {
        return parsedLrc to true
    }
    val plain = rawText.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { LyricLine(0L, it) }
        .toList()
    return plain to false
}
