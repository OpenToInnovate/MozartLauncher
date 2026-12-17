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
import java.nio.ByteBuffer
import kotlin.math.ceil

/**
 * GPU texture atlases for app icons (RGBA8) and anti-aliased text/clock strings (R8).
 *
 * - Keeps CPU icon bitmaps in memory so EGL context loss/recreation restores icons automatically.
 * - Text cache misses rasterize once into a recycled ALPHA_8 scratch bitmap; 0 rasterizations
 *   occur during scrolling or spring animations.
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

    private var scratchTextBitmap: Bitmap? = null
    private var scratchTextCanvas: Canvas? = null
    private var scratchByteBuffer: ByteBuffer? = null

    fun initGl() {
        val textures = IntArray(2)
        GLES30.glGenTextures(2, textures, 0)
        iconTextureId = textures[0]
        textTextureId = textures[1]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, iconTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, ICON_ATLAS_SIZE, ICON_ATLAS_SIZE)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_R8, TEXT_ATLAS_SIZE, TEXT_ATLAS_SIZE)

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

    /** Registers or updates a CPU icon bitmap and schedules GPU upload on the render thread. */
    fun putIconBitmap(appId: String, bitmap: Bitmap) {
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
                cpuIconBitmaps[id]?.let { list.add(id to it) }
            }
            pendingIconUploads.clear()
            list
        }

        if (toUpload.isEmpty()) return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, iconTextureId)
        for ((appId, bitmap) in toUpload) {
            val existing = gpuIconRegions[appId]
            val region = if (existing != null && existing.width == bitmap.width && existing.height == bitmap.height) {
                existing
            } else {
                iconPacker.allocate(bitmap.width, bitmap.height, padding = 2) ?: run {
                    // Atlas full: reset and re-upload active set on next cycle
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
        val roundedSize = sizePx.toInt().coerceAtLeast(10)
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

        val fm = textPaint.fontMetrics
        val measuredW = ceil(textPaint.measureText(displayText)).toInt().coerceAtLeast(1)
        val w = if (roundedMaxW > 0) measuredW.coerceAtMost(roundedMaxW) else measuredW
        val h = ceil(fm.descent - fm.ascent).toInt().coerceAtLeast(1)

        var region = textPacker.allocate(w, h, padding = 1)
        if (region == null) {
            // Evict & restart cleanly if atlas fills after heavy search/notifications
            textPacker.reset()
            textRegions.clear()
            region = textPacker.allocate(w, h, padding = 1) ?: return null
        }

        ensureScratchBuffers(w, h)
        val bmp = scratchTextBitmap ?: return null
        val canvas = scratchTextCanvas ?: return null
        val byteBuf = scratchByteBuffer ?: return null

        bmp.eraseColor(Color.TRANSPARENT)
        canvas.drawText(displayText, 0f, -fm.ascent, textPaint)

        byteBuf.clear()
        val rowBytes = w
        val fullStride = bmp.rowBytes
        val allPixels = ByteArray(fullStride * bmp.height)
        val tempBuf = ByteBuffer.wrap(allPixels)
        bmp.copyPixelsToBuffer(tempBuf)

        for (row in 0 until h) {
            byteBuf.put(allPixels, row * fullStride, rowBytes)
        }
        byteBuf.flip()

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            region.x,
            region.y,
            w,
            h,
            GLES30.GL_RED,
            GLES30.GL_UNSIGNED_BYTE,
            byteBuf
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        val entry = TextRegion(region, w.toFloat(), h.toFloat())
        textRegions[key] = entry
        return entry
    }

    private fun ensureScratchBuffers(minW: Int, minH: Int) {
        val current = scratchTextBitmap
        val neededW = maxOf(minW, current?.width ?: 512)
        val neededH = maxOf(minH, current?.height ?: 256)
        if (current == null || current.width < minW || current.height < minH) {
            current?.recycle()
            val bmp = Bitmap.createBitmap(neededW, neededH, Bitmap.Config.ALPHA_8)
            scratchTextBitmap = bmp
            scratchTextCanvas = Canvas(bmp)
            scratchByteBuffer = ByteBuffer.allocateDirect(neededW * neededH)
        } else if ((scratchByteBuffer?.capacity() ?: 0) < minW * minH) {
            scratchByteBuffer = ByteBuffer.allocateDirect(neededW * neededH)
        }
    }

    fun releaseGl() {
        val textures = intArrayOf(iconTextureId, textTextureId)
        GLES30.glDeleteTextures(2, textures, 0)
        iconTextureId = 0
        textTextureId = 0
        gpuIconRegions.clear()
        textRegions.clear()
    }

    fun releaseAll() {
        releaseGl()
        scratchTextBitmap?.recycle()
        scratchTextBitmap = null
        scratchTextCanvas = null
        scratchByteBuffer = null
    }

    companion object {
        const val ICON_ATLAS_SIZE = 2048
        const val TEXT_ATLAS_SIZE = 2048
    }
}
