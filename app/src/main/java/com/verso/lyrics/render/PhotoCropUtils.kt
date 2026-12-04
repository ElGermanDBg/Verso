package com.verso.lyrics.render

import android.graphics.Bitmap
import android.graphics.Matrix
import com.verso.lyrics.model.PhotoCropRect
import kotlin.math.roundToInt

/** Utilidades puras para validar y aplicar recortes, rotaciones y volteo sobre la foto original. */
object PhotoCropUtils {

    private const val MIN_SPAN = 0.1f

    fun sanitizeCropRect(crop: PhotoCropRect): PhotoCropRect {
        val rawLeft = crop.left.coerceIn(0f, 1f - MIN_SPAN)
        val rawTop = crop.top.coerceIn(0f, 1f - MIN_SPAN)
        val rawRight = crop.right.coerceIn(rawLeft + MIN_SPAN, 1f)
        val rawBottom = crop.bottom.coerceIn(rawTop + MIN_SPAN, 1f)
        val normalizedRot = (((crop.rotationDeg % 360) + 360) % 360 / 90) * 90
        return PhotoCropRect(
            left = rawLeft,
            top = rawTop,
            right = rawRight,
            bottom = rawBottom,
            rotationDeg = normalizedRot,
            flipHorizontal = crop.flipHorizontal
        )
    }

    fun applyCrop(source: Bitmap, rawCrop: PhotoCropRect): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
        val crop = sanitizeCropRect(rawCrop)
        if (crop.isDefault) return source

        val oriented = if (crop.rotationDeg != 0 || crop.flipHorizontal) {
            val matrix = Matrix().apply {
                if (crop.flipHorizontal) {
                    postScale(-1f, 1f)
                }
                if (crop.rotationDeg != 0) {
                    postRotate(crop.rotationDeg.toFloat())
                }
            }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        } else {
            source
        }

        val x = (crop.left * oriented.width).roundToInt().coerceIn(0, (oriented.width - 1).coerceAtLeast(0))
        val y = (crop.top * oriented.height).roundToInt().coerceIn(0, (oriented.height - 1).coerceAtLeast(0))
        val w = ((crop.right - crop.left) * oriented.width).roundToInt()
            .coerceIn(1, (oriented.width - x).coerceAtLeast(1))
        val h = ((crop.bottom - crop.top) * oriented.height).roundToInt()
            .coerceIn(1, (oriented.height - y).coerceAtLeast(1))

        val isFullArea = x == 0 && y == 0 && w == oriented.width && h == oriented.height
        if (isFullArea) {
            return oriented
        }

        val cropped = Bitmap.createBitmap(oriented, x, y, w, h)
        if (oriented !== source && oriented !== cropped && !oriented.isRecycled) {
            oriented.recycle()
        }
        return cropped
    }
}
