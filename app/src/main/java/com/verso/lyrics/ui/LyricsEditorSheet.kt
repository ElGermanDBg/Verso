package com.verso.lyrics.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verso.lyrics.model.LyricLine
import com.verso.lyrics.model.formatLyricsAsLrc
import com.verso.lyrics.model.parseManualLyricsInput
import com.verso.lyrics.ui.theme.VersoAccent
import com.verso.lyrics.ui.theme.VersoBorder
import com.verso.lyrics.ui.theme.VersoGold
import com.verso.lyrics.ui.theme.VersoSurface
import com.verso.lyrics.ui.theme.VersoSurfaceElevated
import com.verso.lyrics.ui.theme.VersoTextSecondary

internal fun finalizeTapSyncedLyrics(lines: List<LyricLine>, taggedCount: Int): List<LyricLine> {
    if (lines.isEmpty()) return emptyList()
    val safeTaggedCount = taggedCount.coerceIn(0, lines.size)
    if (safeTaggedCount == 0) return lines
    val lastTaggedTime = lines.take(safeTaggedCount).maxOfOrNull { it.timeMs.coerceAtLeast(0L) } ?: 0L
    val normalized = lines.mapIndexed { idx, line ->
        if (idx < safeTaggedCount) {
            line
        } else {
            val stepOffset = (idx - safeTaggedCount + 1).toLong() * 2_000L
            line.copy(timeMs = lastTaggedTime + stepOffset)
        }
    }
    return normalized.sortedBy { it.timeMs }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsEditorSheet(
    lines: List<LyricLine>,
    isSynced: Boolean,
    clipStartMs: Long,
    clipDurationMs: Long,
    currentPositionMs: Long,
    isPlaying: Boolean,
    hasTrack: Boolean,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSaveLyrics: (List<LyricLine>, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var subTab by remember { mutableIntStateOf(0) }
    var rawText by remember(lines, isSynced) {
        mutableStateOf(formatLyricsAsLrc(lines, isSynced))
    }

    val parsedPreview = remember(rawText, clipStartMs, clipDurationMs) {
        parseManualLyricsInput(rawText, clipStartMs, clipDurationMs)
    }

    val tapLines = remember(parsedPreview.first) {
        mutableStateListOf<LyricLine>().apply { addAll(parsedPreview.first) }
    }
    var tapCursor by remember(parsedPreview.first) { mutableIntStateOf(0) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = VersoSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Text(
                text = "Editor de letras",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(10.dp))

            StudioSegmentedBar(
                options = listOf("Editar texto", "Sincronizar (Tap)"),
                selectedIndex = subTab,
                onSelect = { nextTab ->
                    if (subTab == 1 && nextTab == 0 && tapCursor > 0) {
                        val finalized = finalizeTapSyncedLyrics(tapLines.toList(), tapCursor)
                        rawText = formatLyricsAsLrc(finalized, synced = true)
                    }
                    subTab = nextTab
                }
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (subTab == 0) {
                Text(
                    text = "Pega o edita los versos (uno por línea). También puedes usar marcas [mm:ss.xx].",
                    fontSize = 11.sp,
                    color = VersoTextSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    placeholder = { Text("Escribe o pega la letra aquí…") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    shape = RoundedCornerShape(14.dp)
                )

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancelar")
                    }
                    Button(
                        onClick = {
                            val (parsed, synced) = parseManualLyricsInput(rawText, clipStartMs, clipDurationMs)
                            onSaveLyrics(parsed, synced)
                            onDismiss()
                        },
                        enabled = rawText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = VersoAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Guardar letra", fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                if (tapLines.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Primero escribe o pega al menos un verso en \"Editar texto\".",
                            color = VersoTextSecondary
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(VersoSurfaceElevated)
                            .border(1.dp, VersoBorder, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(if (hasTrack) VersoAccent else VersoBorder)
                                    .clickable(enabled = hasTrack) { onTogglePlay() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "Pausar" else "Reproducir",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = formatMs(currentPositionMs),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = Color.White
                                )
                                Text(
                                    text = "Verso ${tapCursor.coerceAtMost(tapLines.size)} de ${tapLines.size}",
                                    fontSize = 11.sp,
                                    color = VersoTextSecondary
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                tapCursor = 0
                                if (hasTrack) onSeekTo(clipStartMs)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reiniciar", fontSize = 11.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val currentLine = tapLines.getOrNull(tapCursor)
                    val prevLine = tapLines.getOrNull(tapCursor - 1)
                    val nextLine = tapLines.getOrNull(tapCursor + 1)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(VersoSurfaceElevated)
                            .border(1.dp, VersoBorder, RoundedCornerShape(16.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (prevLine != null) {
                            Text(
                                text = "${formatMs(prevLine.timeMs)}  ${prevLine.text}",
                                fontSize = 12.sp,
                                color = VersoTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }

                        Text(
                            text = currentLine?.text ?: "¡Todos los versos sincronizados!",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (currentLine != null) Color.White else VersoGold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (nextLine != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Siguiente: ${nextLine.text}",
                                fontSize = 12.sp,
                                color = VersoTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = {
                            if (tapCursor < tapLines.size) {
                                val stamped = tapLines[tapCursor].copy(timeMs = currentPositionMs.coerceAtLeast(0L))
                                tapLines[tapCursor] = stamped
                                tapCursor++
                            }
                        },
                        enabled = tapCursor < tapLines.size,
                        colors = ButtonDefaults.buttonColors(containerColor = VersoAccent),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Icon(Icons.Rounded.TouchApp, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (tapCursor < tapLines.size) "Marcar verso actual" else "Completado",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val finalized = finalizeTapSyncedLyrics(tapLines.toList(), tapCursor)
                            onSaveLyrics(finalized, true)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = VersoGold, contentColor = Color.Black),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp)
                    ) {
                        Text("Guardar sincronía", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
