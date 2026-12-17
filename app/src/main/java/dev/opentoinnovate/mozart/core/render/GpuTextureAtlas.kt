package dev.opentoinnovate.mozart.core.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.ceil

/**
 * GPU texture atlases for app icons (RGBA8) and anti-aliased text/clock strings (RGBA8).
 *
 * - Keeps CPU icon bitmaps in memory so EGL context loss/recreation restores icons automatically.
 * - Text cache misses rasterize once into an ARGB_8888 bitmap and upload via GLUtils.texSubImage2D;
 *   0 rasterizations occur during scrolling or spring animations.
 */
class GpuTextureAtlas {

    data class TextKey(
        val text: String,
        val sizePx: Int,
        val bold: Boolean,
        val maxWidthPx: Int
    )

    data class TextRegion(
        val region: AtlasPacker.Region,
        val drawWidth: Float,
        val drawHeight: Float
    )

    var iconTextureId: Int = 0
        private set
    var textTextureId: Int = 0
        private set

    private val iconPacker = AtlasPacker(ICON_ATLAS_SIZE, ICON_ATLAS_SIZE)
    private val textPacker = AtlasPacker(TEXT_ATLAS_SIZE, TEXT_ATLAS_SIZE)

    private val cpuIconBitmaps = HashMap<String, Bitmap>()
    private val gpuIconRegions = HashMap<String, AtlasPacker.Region>()
    private val pendingIconUploads = ArrayList<String>()

    private val textRegions = HashMap<TextKey, TextRegion>(256)

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
    }
    private val regularTypeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun initGl() {
        val textures = IntArray(2)
        GLES30.glGenTextures(2, textures, 0)
        iconTextureId = textures[0]
        textTextureId = textures[1]

        initRgbaTexture(iconTextureId, ICON_ATLAS_SIZE)
        initRgbaTexture(textTextureId, TEXT_ATLAS_SIZE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        // Reset GPU-side atlas tracking and re-queue any CPU bitmaps after EGL recreation
        iconPacker.reset()
        gpuIconRegions.clear()
        textPacker.reset()
        textRegions.clear()
        synchronized(pendingIconUploads) {
            pendingIconUploads.clear()
            pendingIconUploads.addAll(cpuIconBitmaps.keys)
        }
    }

    private fun initRgbaTexture(texId: Int, size: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA,
            size,
            size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
    }

    /** Registers or updates a CPU icon bitmap and schedules GPU upload on the render thread. */
    fun putIconBitmap(appId: String, bitmap: Bitmap) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return
        synchronized(pendingIconUploads) {
            cpuIconBitmaps[appId] = bitmap
            if (!pendingIconUploads.contains(appId)) {
                pendingIconUploads.add(appId)
            }
        }
    }

    /** Uploads any pending icon bitmaps to the GPU atlas. Must be called on the render thread. */
    fun flushPendingIcons() {
        if (iconTextureId == 0) return
        val toUpload: List<Pair<String, Bitmap>> = synchronized(pendingIconUploads) {
            if (pendingIconUploads.isEmpty()) return
            val list = ArrayList<Pair<String, Bitmap>>(pendingIconUploads.size)
            for (id in pendingIconUploads) {
                cpuIconBitmaps[id]?.let { bmp ->
                    if (!bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                        list.add(id to bmp)
                    }
                }
            }
            pendingIconUploads.clear()
            list
        }

        if (toUpload.isEmpty()) return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, iconTextureId)
        for ((appId, bitmap) in toUpload) {
            if (bitmap.isRecycled) continue
            val existing = gpuIconRegions[appId]
            val region = if (existing != null && existing.width == bitmap.width && existing.height == bitmap.height) {
                existing
            } else {
                iconPacker.allocate(bitmap.width, bitmap.height, padding = 2) ?: run {
                    iconPacker.reset()
                    gpuIconRegions.clear()
                    iconPacker.allocate(bitmap.width, bitmap.height, padding = 2)
                }
            }
            if (region != null) {
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, region.x, region.y, bitmap)
                gpuIconRegions[appId] = region
            }
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    fun getIconRegion(appId: String): AtlasPacker.Region? = gpuIconRegions[appId]

    /**
     * Returns cached GPU atlas region for [text], rasterizing and uploading on cache miss.
     * Must be called on the render thread.
     */
    fun getOrCreateText(
        text: String,
        sizePx: Float,
        bold: Boolean = false,
        maxWidthPx: Float = 0f
    ): TextRegion? {
        if (text.isEmpty() || textTextureId == 0) return null
        val roundedSize = sizePx.toInt().coerceIn(10, 512)
        val roundedMaxW = maxWidthPx.toInt().coerceAtLeast(0)
        val key = TextKey(text, roundedSize, bold, roundedMaxW)
        textRegions[key]?.let { return it }

        textPaint.textSize = roundedSize.toFloat()
        textPaint.typeface = if (bold) mediumTypeface else regularTypeface

        val displayText = if (roundedMaxW > 0) {
            TextUtils.ellipsize(text, textPaint, roundedMaxW.toFloat(), TextUtils.TruncateAt.END).toString()
        } else {
            text
        }
        if (displayText.isEmpty()) return null

        val fm = textPaint.fontMetrics
        val measuredW = ceil(textPaint.measureText(displayText)).toInt().coerceAtLeast(1)
        val w = (if (roundedMaxW > 0) measuredW.coerceAtMost(roundedMaxW) else measuredW)
            .coerceIn(1, TEXT_ATLAS_SIZE - 4)
        val h = ceil(fm.descent - fm.ascent).toInt().coerceIn(1, TEXT_ATLAS_SIZE - 4)

        var region = textPacker.allocate(w, h, padding = 1)
        if (region == null) {
            textPacker.reset()
            textRegions.clear()
            region = textPacker.allocate(w, h, padding = 1) ?: return null
        }

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.TRANSPARENT)
            canvas.drawText(displayText, 0f, -fm.ascent, textPaint)

            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textTextureId)
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, region.x, region.y, bmp)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        } finally {
            bmp.recycle()
        }

        val entry = TextRegion(region, w.toFloat(), h.toFloat())
        textRegions[key] = entry
        return entry
    }

    fun releaseGl() {
        val textures = intArrayOf(iconTextureId, textTextureId)
        if (iconTextureId != 0 || textTextureId != 0) {
            GLES30.glDeleteTextures(2, textures, 0)
        }
        iconTextureId = 0
        textTextureId = 0
        gpuIconRegions.clear()
        textRegions.clear()
    }

    fun releaseAll() {
        releaseGl()
    }

    companion object {
        const val ICON_ATLAS_SIZE = 2048
        const val TEXT_ATLAS_SIZE = 2048
    }
}
