package com.corterapido.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import kotlin.math.abs

enum class CropPreset(@StringRes val labelRes: Int, val targetRatio: Float?) {
    ORIGINAL(R.string.crop_original, null),
    HORIZONTAL_16_9(R.string.crop_16_9, 16f / 9f),
    VERTICAL_9_16(R.string.crop_9_16, 9f / 16f),
    SQUARE_1_1(R.string.crop_1_1, 1f),
    PORTRAIT_4_5(R.string.crop_4_5, 4f / 5f),
    CLASSIC_4_3(R.string.crop_4_3, 4f / 3f),
    VERTICAL_3_4(R.string.crop_3_4, 3f / 4f),
    FREE(R.string.crop_free, null)
}

data class CropConfig(
    val preset: CropPreset = CropPreset.ORIGINAL,
    val leftPercent: Float = 0f,
    val rightPercent: Float = 100f,
    val topPercent: Float = 0f,
    val bottomPercent: Float = 100f
) {
    fun isActive(): Boolean {
        if (preset == CropPreset.ORIGINAL) return false
        if (preset == CropPreset.FREE) {
            return leftPercent > 0f || rightPercent < 100f || topPercent > 0f || bottomPercent < 100f
        }
        return true
    }

    @OptIn(UnstableApi::class)
    fun toMedia3Crop(context: Context, videoUri: Uri): Crop? {
        if (!isActive()) return null

        if (preset == CropPreset.FREE) {
            if (!leftPercent.isFinite() || !rightPercent.isFinite() || !topPercent.isFinite() || !bottomPercent.isFinite()) {
                return null
            }
            val safeLeft = leftPercent.coerceIn(0f, 95f)
            val safeRight = rightPercent.coerceIn(safeLeft + 5f, 100f)
            val safeTop = topPercent.coerceIn(0f, 95f)
            val safeBottom = bottomPercent.coerceIn(safeTop + 5f, 100f)
            val l = (safeLeft / 50f) - 1f
            val r = (safeRight / 50f) - 1f
            val t = 1f - (safeTop / 50f)
            val b = 1f - (safeBottom / 50f)
            if (l >= r || b >= t) return null
            return Crop(l, r, b, t)
        }

        val target = preset.targetRatio ?: return null
        val (videoWidth, videoHeight) = readVideoDimensions(context, videoUri)
        if (videoWidth <= 0 || videoHeight <= 0) return null

        val currentRatio = videoWidth.toFloat() / videoHeight.toFloat()
        if (abs(currentRatio - target) < 0.01f) return null

        return if (currentRatio > target) {
            val halfWidth = (target / currentRatio).coerceIn(0.05f, 1f)
            Crop(-halfWidth, halfWidth, -1f, 1f)
        } else {
            val halfHeight = (currentRatio / target).coerceIn(0.05f, 1f)
            Crop(-1f, 1f, -halfHeight, halfHeight)
        }
    }

    private fun readVideoDimensions(context: Context, uri: Uri): Pair<Int, Int> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                height to width
            } else {
                width to height
            }
        } catch (_: Exception) {
            0 to 0
        } finally {
            runCatching { retriever.release() }
        }
    }
}
