package com.verso.lyrics.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verso.lyrics.model.LyricLine
import com.verso.lyrics.model.computeLyricClipRange
import com.verso.lyrics.model.resolveClipLyricBounds
import com.verso.lyrics.ui.theme.VersoAccent
import com.verso.lyrics.ui.theme.VersoBorder
import com.verso.lyrics.ui.theme.VersoGold
import com.verso.lyrics.ui.theme.VersoSurface
import com.verso.lyrics.ui.theme.VersoSurfaceElevated
import com.verso.lyrics.ui.theme.VersoTextSecondary
import kotlin.math.abs
import kotlin.math.sin

/**
 * Scrubber visual estilo Instagram Stories con 48 barras de onda,
 * ventana deslizable para [clipStartMs..clipStartMs+clipDurationMs]
 * e indicador en vivo de [currentPositionMs].
 */
@Composable
fun InstagramClipScrubber(
    trackId: Long,
    totalDurationMs: Long,
    clipStartMs: Long,
    clipDurationMs: Long,
    currentPositionMs: Long,
    onClipStartChange: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val safeTotal = totalDurationMs.coerceAtLeast(1L)
    val maxStart = (safeTotal - clipDurationMs).coerceAtLeast(0L)
    val latestStart by rememberUpdatedState(clipStartMs)
    val latestOnChange by rememberUpdatedState(onClipStartChange)
    var dragStartMs by remember { mutableLongStateOf(clipStartMs) }
    var dragAccumPx by remember { mutableLongStateOf(0L) }

    val bars = remember(trackId) {
        List(48) { idx ->
            val seed = sin((idx + 1) * 0.72 + (trackId % 97) * 0.31)
            val wave = abs(seed).toFloat()
            (0.24f + 0.72f * wave).coerceIn(0.22f, 0.96f)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(VersoSurfaceElevated)
            .pointerInput(safeTotal, clipDurationMs) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val tapMs = ((offset.x / w) * safeTotal).toLong()
                    val centeredStart = (tapMs - clipDurationMs / 2L).coerceIn(0L, maxStart)
                    latestOnChange(centeredStart)
                }
            }
            .pointerInput(safeTotal, clipDurationMs) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragStartMs = latestStart
                        dragAccumPx = 0L
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val deltaMs = ((dragAmount / w) * safeTotal).toLong()
                        dragAccumPx += deltaMs
                        val next = (dragStartMs + dragAccumPx).coerceIn(0L, maxStart)
                        latestOnChange(next)
                    }
                )
            }
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSizeCompat()) {
            val w = size.width
            val h = size.height
            val startFrac = (clipStartMs.toFloat() / safeTotal).coerceIn(0f, 1f)
            val endFrac = ((clipStartMs + clipDurationMs).toFloat() / safeTotal).coerceIn(startFrac, 1f)
            val winLeft = startFrac * w
            val winRight = endFrac * w
            val winW = (winRight - winLeft).coerceAtLeast(10f)

            // Fondo de ventana activa
            drawRoundRect(
                color = VersoAccent.copy(alpha = 0.16f),
                topLeft = Offset(winLeft, 0f),
                size = Size(winW, h),
                cornerRadius = CornerRadius(10f, 10f)
            )

            // Barras de onda
            val count = bars.size
            val slotW = w / count
            val barW = (slotW * 0.56f).coerceAtLeast(2.5f)
            val corner = CornerRadius(barW / 2f, barW / 2f)

            bars.forEachIndexed { idx, amp ->
                val cx = idx * slotW + slotW * 0.5f
                val inWindow = cx in winLeft..winRight
                val barH = h * amp * 0.84f
                val top = (h - barH) / 2f
                drawRoundRect(
                    color = if (inWindow) Color.White else Color.White.copy(alpha = 0.22f),
                    topLeft = Offset(cx - barW / 2f, top),
                    size = Size(barW, barH),
                    cornerRadius = corner
                )
            }

            // Borde resaltado de la ventana activa
            drawRoundRect(
                color = VersoAccent,
                topLeft = Offset(winLeft, 1f),
                size = Size(winW, h - 2f),
                cornerRadius = CornerRadius(10f, 10f),
                style = Stroke(width = 3f)
            )

            // Playhead en vivo dentro del tramo
            val playFrac = (currentPositionMs.toFloat() / safeTotal).coerceIn(0f, 1f)
            val playX = playFrac * w
            drawLine(
                color = VersoGold,
                start = Offset(playX, 0f),
                end = Offset(playX, h),
                strokeWidth = 3.5f
            )
        }
    }
}

@Composable
private fun Modifier.fillMaxSizeCompat(): Modifier = this
    .fillMaxWidth()
    .fillMaxHeight()

/**
 * Bloquea la propagación de scroll vertical residual hacia el gesto de cierre de `ModalBottomSheet`
 * para que las listas internas puedan subir y bajar libremente sin colapsar el menú.
 */
@Composable
internal fun rememberBlockSheetScrollConnection(): NestedScrollConnection = remember {
    object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset = Offset(0f, available.y)

        override suspend fun onPostFling(
            consumed: Velocity,
            available: Velocity
        ): Velocity = Velocity(0f, available.y)
    }
}

private enum class LyricPickTarget { START, END }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricLinePickerSheet(
    lines: List<LyricLine>,
    isSynced: Boolean,
    clipStartMs: Long,
    clipDurationMs: Long,
    totalDurationMs: Long,
    lyricsOffsetMs: Int,
    onSelectRange: (startMs: Long, durationMs: Long) -> Unit,
    onOpenSearchLyrics: () -> Unit,
    onOpenLyricsEditor: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()

    val initialBounds = remember(lines, clipStartMs, clipDurationMs, lyricsOffsetMs) {
        resolveClipLyricBounds(lines, clipStartMs, clipDurationMs, lyricsOffsetMs)
    }
    var selectedStartIdx by remember(lines) {
        mutableIntStateOf(initialBounds?.startIndex ?: 0)
    }
    var selectedEndIdx by remember(lines) {
        mutableIntStateOf(initialBounds?.endIndex ?: 0)
    }
    var pickTarget by remember { mutableStateOf(LyricPickTarget.START) }

    val computedRange = remember(lines, selectedStartIdx, selectedEndIdx, lyricsOffsetMs, totalDurationMs) {
        computeLyricClipRange(
            lines = lines,
            startIndex = selectedStartIdx,
            endIndex = selectedEndIdx,
            lyricsOffsetMs = lyricsOffsetMs,
            totalDurationMs = totalDurationMs
        )
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty() && selectedStartIdx in lines.indices) {
            listState.scrollToItem((selectedStartIdx - 2).coerceAtLeast(0))
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = VersoSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Elige el tramo con la letra",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cerrar",
                        tint = VersoTextSecondary
                    )
                }
            }
            Text(
                text = if (pickTarget == LyricPickTarget.START) {
                    "1. Toca la primera letra donde empieza el video"
                } else {
                    "2. Toca la última letra donde termina el video"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (pickTarget == LyricPickTarget.START) VersoAccent else VersoGold,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(10.dp))

            if (lines.isEmpty() || !isSynced) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (lines.isEmpty()) {
                                "Esta canción aún no tiene letra cargada."
                            } else {
                                "Esta letra no tiene marcas de tiempo sincronizadas."
                            },
                            color = VersoTextSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = {
                            onDismiss()
                            onOpenSearchLyrics()
                        }) {
                            Text("Buscar letra sincronizada")
                        }
                        if (onOpenLyricsEditor != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            androidx.compose.material3.OutlinedButton(onClick = {
                                onDismiss()
                                onOpenLyricsEditor()
                            }) {
                                Text("Escribir o sincronizar letra")
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val startText = lines.getOrNull(selectedStartIdx)?.text.orEmpty()
                    val endText = lines.getOrNull(selectedEndIdx)?.text.orEmpty()
                    val startTimeLabel = computedRange?.let { formatMs(it.startMs) } ?: "--:--"
                    val endTimeLabel = computedRange?.let { formatMs(it.endMs) } ?: "--:--"

                    LyricBoundTargetCard(
                        label = "INICIO",
                        timeLabel = startTimeLabel,
                        lyricText = startText,
                        accentColor = VersoAccent,
                        selected = pickTarget == LyricPickTarget.START,
                        modifier = Modifier.weight(1f),
                        onClick = { pickTarget = LyricPickTarget.START }
                    )
                    LyricBoundTargetCard(
                        label = "ÚLTIMA LETRA",
                        timeLabel = endTimeLabel,
                        lyricText = endText,
                        accentColor = VersoGold,
                        selected = pickTarget == LyricPickTarget.END,
                        modifier = Modifier.weight(1f),
                        onClick = { pickTarget = LyricPickTarget.END }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                val blockSheetScroll = rememberBlockSheetScrollConnection()
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .nestedScroll(blockSheetScroll),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(lines, key = { idx, line -> "${line.timeMs}_$idx" }) { idx, line ->
                        val effectiveStart = (line.timeMs - lyricsOffsetMs).coerceAtLeast(0L)
                        val inRange = idx in selectedStartIdx..selectedEndIdx
                        val isStart = idx == selectedStartIdx
                        val isEnd = idx == selectedEndIdx

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (inRange) VersoAccent.copy(alpha = 0.16f) else VersoSurfaceElevated
                                )
                                .border(
                                    width = if (isStart || isEnd) 1.dp else 0.dp,
                                    color = when {
                                        isStart -> VersoAccent.copy(alpha = 0.7f)
                                        isEnd -> VersoGold.copy(alpha = 0.7f)
                                        else -> Color.Transparent
                                    },
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    if (pickTarget == LyricPickTarget.START) {
                                        selectedStartIdx = idx
                                        if (selectedEndIdx < idx) {
                                            selectedEndIdx = idx
                                        }
                                        pickTarget = LyricPickTarget.END
                                    } else {
                                        if (idx < selectedStartIdx) {
                                            selectedStartIdx = idx
                                        } else {
                                            selectedEndIdx = idx
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (inRange) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(22.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(if (isEnd && !isStart) VersoGold else VersoAccent)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = formatMs(effectiveStart),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = when {
                                    isEnd && !isStart -> VersoGold
                                    inRange -> VersoAccent
                                    else -> VersoTextSecondary
                                }
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = line.text,
                                color = Color.White,
                                fontWeight = if (inRange) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isStart || isEnd) {
                                Spacer(modifier = Modifier.width(8.dp))
                                val badgeText = when {
                                    isStart && isEnd -> "INICIO • FIN"
                                    isStart -> "INICIO"
                                    else -> "FIN"
                                }
                                val badgeColor = if (isEnd && !isStart) VersoGold else VersoAccent
                                Text(
                                    text = badgeText,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = badgeColor,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(badgeColor.copy(alpha = 0.18f))
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                if (computedRange != null) {
                    val lineCount = (computedRange.endIndex - computedRange.startIndex + 1).coerceAtLeast(1)
                    val secLabel = ((computedRange.durationMs + 500L) / 1000L).coerceAtLeast(1L)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(VersoSurfaceElevated)
                            .border(1.dp, VersoBorder, RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${formatMs(computedRange.startMs)} — ${formatMs(computedRange.endMs)} • ${secLabel}s",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "$lineCount ${if (lineCount == 1) "verso" else "versos"} seleccionados",
                                fontSize = 11.sp,
                                color = VersoTextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Button(
                            onClick = {
                                onSelectRange(computedRange.startMs, computedRange.durationMs)
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = VersoAccent),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Aplicar tramo", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricBoundTargetCard(
    label: String,
    timeLabel: String,
    lyricText: String,
    accentColor: Color,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) accentColor.copy(alpha = 0.14f) else VersoSurfaceElevated)
            .border(
                width = 1.dp,
                color = if (selected) accentColor else VersoBorder,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                color = accentColor
            )
            Text(
                text = timeLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = VersoTextSecondary
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = lyricText.ifBlank { "Sin letra" },
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
