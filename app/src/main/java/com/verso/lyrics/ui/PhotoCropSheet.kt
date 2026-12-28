package com.verso.lyrics.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verso.lyrics.model.PhotoCropRect
import com.verso.lyrics.model.StoryAspectRatio
import com.verso.lyrics.render.PhotoCropUtils
import com.verso.lyrics.ui.theme.VersoAccent
import com.verso.lyrics.ui.theme.VersoBg
import com.verso.lyrics.ui.theme.VersoGold
import com.verso.lyrics.ui.theme.VersoTextSecondary
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CropDragTarget {
    NONE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE
}

private enum class CropAspectOption(val label: String, val ratio: Float?) {
    FREE("Libre", null),
    STORY("9:16", StoryAspectRatio.STORY_9_16.ratio),
    FEED("4:5", StoryAspectRatio.FEED_4_5.ratio),
    SQUARE("1:1", StoryAspectRatio.SQUARE_1_1.ratio)
}

@Composable
fun PhotoCropDialog(
    rawBitmap: Bitmap,
    initialCrop: PhotoCropRect,
    onApplyCrop: (PhotoCropRect) -> Unit,
    onDismiss: () -> Unit
) {
    var left by remember(initialCrop) { mutableFloatStateOf(initialCrop.left) }
    var top by remember(initialCrop) { mutableFloatStateOf(initialCrop.top) }
    var right by remember(initialCrop) { mutableFloatStateOf(initialCrop.right) }
    var bottom by remember(initialCrop) { mutableFloatStateOf(initialCrop.bottom) }
    var rotationDeg by remember(initialCrop) { mutableIntStateOf(initialCrop.rotationDeg) }
    var flipH by remember(initialCrop) { mutableStateOf(initialCrop.flipHorizontal) }
    var aspectOption by remember { mutableStateOf(CropAspectOption.FREE) }

    val orientedBitmap = remember(rawBitmap, rotationDeg, flipH) {
        PhotoCropUtils.applyCrop(
            rawBitmap,
            PhotoCropRect(rotationDeg = rotationDeg, flipHorizontal = flipH)
        )
    }
    val imageBitmap = remember(orientedBitmap) { orientedBitmap.asImageBitmap() }

    fun applyAspectConstraint(targetRatio: Float?) {
        if (targetRatio == null) return
        val imgW = orientedBitmap.width.toFloat().coerceAtLeast(1f)
        val imgH = orientedBitmap.height.toFloat().coerceAtLeast(1f)
        val normRatio = targetRatio * (imgH / imgW)

        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        var curW = (right - left).coerceAtLeast(0.15f)
        var curH = curW / normRatio
        if (curH > 0.96f) {
            curH = 0.96f
            curW = curH * normRatio
        }
        if (curW > 0.96f) {
            curW = 0.96f
            curH = curW / normRatio
        }
        val halfW = (curW / 2f).coerceIn(0.08f, 0.5f)
        val halfH = (curH / 2f).coerceIn(0.08f, 0.5f)
        val safeCx = cx.coerceIn(halfW, 1f - halfW)
        val safeCy = cy.coerceIn(halfH, 1f - halfH)
        left = (safeCx - halfW).coerceIn(0f, 1f)
        right = (safeCx + halfW).coerceIn(0f, 1f)
        top = (safeCy - halfH).coerceIn(0f, 1f)
        bottom = (safeCy + halfH).coerceIn(0f, 1f)
    }

    LaunchedEffect(rotationDeg) {
        if (aspectOption != CropAspectOption.FREE) {
            applyAspectConstraint(aspectOption.ratio)
        }
    }

    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VersoBg)
            .pointerInput(Unit) {}
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recortar foto",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Restablecer",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VersoAccent,
                    modifier = Modifier.clickable {
                        left = 0f
                        top = 0f
                        right = 1f
                        bottom = 1f
                        rotationDeg = 0
                        flipH = false
                        aspectOption = CropAspectOption.FREE
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            val latestLeft by rememberUpdatedState(left)
            val latestTop by rememberUpdatedState(top)
            val latestRight by rememberUpdatedState(right)
            val latestBottom by rememberUpdatedState(bottom)
            val latestRatio by rememberUpdatedState(aspectOption.ratio)
            var dragTarget by remember { mutableStateOf(CropDragTarget.NONE) }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(orientedBitmap.width, orientedBitmap.height) {
                            detectDragGestures(
                                onDragStart = { pos ->
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val scale = min(w / orientedBitmap.width, h / orientedBitmap.height)
                                    val dispW = orientedBitmap.width * scale
                                    val dispH = orientedBitmap.height * scale
                                    val imgLeft = (w - dispW) / 2f
                                    val imgTop = (h - dispH) / 2f

                                    val cL = imgLeft + latestLeft * dispW
                                    val cT = imgTop + latestTop * dispH
                                    val cR = imgLeft + latestRight * dispW
                                    val cB = imgTop + latestBottom * dispH
                                    val hitR = 46f

                                    dragTarget = when {
                                        hypot(pos.x - cL, pos.y - cT) <= hitR -> CropDragTarget.TOP_LEFT
                                        hypot(pos.x - cR, pos.y - cT) <= hitR -> CropDragTarget.TOP_RIGHT
                                        hypot(pos.x - cL, pos.y - cB) <= hitR -> CropDragTarget.BOTTOM_LEFT
                                        hypot(pos.x - cR, pos.y - cB) <= hitR -> CropDragTarget.BOTTOM_RIGHT
                                        pos.x in cL..cR && pos.y in cT..cB -> CropDragTarget.MOVE
                                        else -> CropDragTarget.NONE
                                    }
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val scale = min(w / orientedBitmap.width, h / orientedBitmap.height)
                                    val dispW = (orientedBitmap.width * scale).coerceAtLeast(1f)
                                    val dispH = (orientedBitmap.height * scale).coerceAtLeast(1f)
                                    val dx = dragAmount.x / dispW
                                    val dy = dragAmount.y / dispH
                                    val minSpan = 0.12f

                                    when (dragTarget) {
                                        CropDragTarget.MOVE -> {
                                            val boxW = latestRight - latestLeft
                                            val boxH = latestBottom - latestTop
                                            val nL = (latestLeft + dx).coerceIn(0f, 1f - boxW)
                                            val nT = (latestTop + dy).coerceIn(0f, 1f - boxH)
                                            left = nL
                                            right = nL + boxW
                                            top = nT
                                            bottom = nT + boxH
                                        }
                                        CropDragTarget.TOP_LEFT -> {
                                            var nL = (latestLeft + dx).coerceIn(0f, latestRight - minSpan)
                                            var nT = (latestTop + dy).coerceIn(0f, latestBottom - minSpan)
                                            latestRatio?.let { ratio ->
                                                val normRatio = ratio * (orientedBitmap.height.toFloat() / orientedBitmap.width.toFloat())
                                                val desiredH = (latestRight - nL) / normRatio
                                                nT = (latestBottom - desiredH).coerceIn(0f, latestBottom - minSpan)
                                                val maxW = (latestBottom - nT) * normRatio
                                                nL = (latestRight - maxW).coerceIn(0f, latestRight - minSpan)
                                            }
                                            left = nL
                                            top = nT
                                        }
                                        CropDragTarget.TOP_RIGHT -> {
                                            var nR = (latestRight + dx).coerceIn(latestLeft + minSpan, 1f)
                                            var nT = (latestTop + dy).coerceIn(0f, latestBottom - minSpan)
                                            latestRatio?.let { ratio ->
                                                val normRatio = ratio * (orientedBitmap.height.toFloat() / orientedBitmap.width.toFloat())
                                                val desiredH = (nR - latestLeft) / normRatio
                                                nT = (latestBottom - desiredH).coerceIn(0f, latestBottom - minSpan)
                                                val maxW = (latestBottom - nT) * normRatio
                                                nR = (latestLeft + maxW).coerceIn(latestLeft + minSpan, 1f)
                                            }
                                            right = nR
                                            top = nT
                                        }
                                        CropDragTarget.BOTTOM_LEFT -> {
                                            var nL = (latestLeft + dx).coerceIn(0f, latestRight - minSpan)
                                            var nB = (latestBottom + dy).coerceIn(latestTop + minSpan, 1f)
                                            latestRatio?.let { ratio ->
                                                val normRatio = ratio * (orientedBitmap.height.toFloat() / orientedBitmap.width.toFloat())
                                                val desiredH = (latestRight - nL) / normRatio
                                                nB = (latestTop + desiredH).coerceIn(latestTop + minSpan, 1f)
                                                val maxW = (nB - latestTop) * normRatio
                                                nL = (latestRight - maxW).coerceIn(0f, latestRight - minSpan)
                                            }
                                            left = nL
                                            bottom = nB
                                        }
                                        CropDragTarget.BOTTOM_RIGHT -> {
                                            var nR = (latestRight + dx).coerceIn(latestLeft + minSpan, 1f)
                                            var nB = (latestBottom + dy).coerceIn(latestTop + minSpan, 1f)
                                            latestRatio?.let { ratio ->
                                                val normRatio = ratio * (orientedBitmap.height.toFloat() / orientedBitmap.width.toFloat())
                                                val desiredH = (nR - latestLeft) / normRatio
                                                nB = (latestTop + desiredH).coerceIn(latestTop + minSpan, 1f)
                                                val maxW = (nB - latestTop) * normRatio
                                                nR = (latestLeft + maxW).coerceIn(latestLeft + minSpan, 1f)
                                            }
                                            right = nR
                                            bottom = nB
                                        }
                                        CropDragTarget.NONE -> Unit
                                    }
                                },
                                onDragEnd = { dragTarget = CropDragTarget.NONE },
                                onDragCancel = { dragTarget = CropDragTarget.NONE }
                            )
                        }
                ) {
                    val scale = min(size.width / orientedBitmap.width, size.height / orientedBitmap.height)
                    val dispW = orientedBitmap.width * scale
                    val dispH = orientedBitmap.height * scale
                    val imgLeft = (size.width - dispW) / 2f
                    val imgTop = (size.height - dispH) / 2f

                    drawImage(
                        image = imageBitmap,
                        dstOffset = IntOffset(imgLeft.roundToInt(), imgTop.roundToInt()),
                        dstSize = IntSize(dispW.roundToInt().coerceAtLeast(1), dispH.roundToInt().coerceAtLeast(1))
                    )

                    val cL = imgLeft + left * dispW
                    val cT = imgTop + top * dispH
                    val cR = imgLeft + right * dispW
                    val cB = imgTop + bottom * dispH
                    val cW = (cR - cL).coerceAtLeast(1f)
                    val cH = (cB - cT).coerceAtLeast(1f)

                    // Scrim oscuro fuera del área de recorte
                    val scrim = Color.Black.copy(alpha = 0.62f)
                    if (cT > imgTop) drawRect(scrim, Offset(imgLeft, imgTop), Size(dispW, cT - imgTop))
                    if (cB < imgTop + dispH) drawRect(scrim, Offset(imgLeft, cB), Size(dispW, imgTop + dispH - cB))
                    if (cL > imgLeft) drawRect(scrim, Offset(imgLeft, cT), Size(cL - imgLeft, cH))
                    if (cR < imgLeft + dispW) drawRect(scrim, Offset(cR, cT), Size(imgLeft + dispW - cR, cH))

                    // Borde y rejilla de tercios
                    drawRect(
                        color = Color.White,
                        topLeft = Offset(cL, cT),
                        size = Size(cW, cH),
                        style = Stroke(width = 2.5f)
                    )
                    val gridColor = Color.White.copy(alpha = 0.35f)
                    drawLine(gridColor, Offset(cL + cW / 3f, cT), Offset(cL + cW / 3f, cB), strokeWidth = 1f)
                    drawLine(gridColor, Offset(cL + 2f * cW / 3f, cT), Offset(cL + 2f * cW / 3f, cB), strokeWidth = 1f)
                    drawLine(gridColor, Offset(cL, cT + cH / 3f), Offset(cR, cT + cH / 3f), strokeWidth = 1f)
                    drawLine(gridColor, Offset(cL, cT + 2f * cH / 3f), Offset(cR, cT + 2f * cH / 3f), strokeWidth = 1f)

                    // Esquinas resaltadas
                    val corners = listOf(
                        Offset(cL, cT),
                        Offset(cR, cT),
                        Offset(cL, cB),
                        Offset(cR, cB)
                    )
                    corners.forEach { corner ->
                        drawCircle(color = VersoAccent, radius = 10f, center = corner)
                        drawCircle(color = Color.White, radius = 5f, center = corner)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CropAspectOption.entries.forEach { option ->
                    FilterChip(
                        selected = aspectOption == option,
                        onClick = {
                            aspectOption = option
                            applyAspectConstraint(option.ratio)
                        },
                        label = { Text(option.label, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { rotationDeg = (rotationDeg + 90) % 360 },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Rotar 90°", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { flipH = !flipH },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Rounded.Flip,
                        contentDescription = null,
                        tint = if (flipH) VersoGold else Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Espejo", fontSize = 12.sp, color = if (flipH) VersoGold else Color.White)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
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
                        onApplyCrop(
                            PhotoCropRect(
                                left = left,
                                top = top,
                                right = right,
                                bottom = bottom,
                                rotationDeg = rotationDeg,
                                flipHorizontal = flipH
                            )
                        )
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = VersoAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Aplicar recorte", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
