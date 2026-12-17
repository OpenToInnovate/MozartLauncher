package dev.opentoinnovate.mozart.core.render

/**
 * Pure Kotlin 2D shelf-packing allocator for GPU texture atlases.
 */
class AtlasPacker(
    val atlasWidth: Int,
    val atlasHeight: Int
) {
    data class Region(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val u0: Float,
        val v0: Float,
        val u1: Float,
        val v1: Float
    )

    private var cursorX = 0
    private var cursorY = 0
    private var shelfHeight = 0
    private var usedPixels = 0L

    val utilization: Float
        get() = usedPixels.toFloat() / (atlasWidth.toLong() * atlasHeight.toLong()).toFloat()

    /**
     * Allocates a sub-rectangle of [width] x [height] pixels plus [padding] around edges.
     * Returns `null` if the atlas cannot fit the requested size.
     */
    fun allocate(width: Int, height: Int, padding: Int = 1): Region? {
        if (width <= 0 || height <= 0) return null
        val totalW = width + padding * 2
        val totalH = height + padding * 2
        if (totalW > atlasWidth || totalH > atlasHeight) return null

        if (cursorX + totalW > atlasWidth) {
            cursorX = 0
            cursorY += shelfHeight
            shelfHeight = 0
        }

        if (cursorY + totalH > atlasHeight) {
            return null
        }

        val rx = cursorX + padding
        val ry = cursorY + padding
        cursorX += totalW
        if (totalH > shelfHeight) {
            shelfHeight = totalH
        }
        usedPixels += totalW.toLong() * totalH.toLong()

        return Region(
            x = rx,
            y = ry,
            width = width,
            height = height,
            u0 = rx.toFloat() / atlasWidth.toFloat(),
            v0 = ry.toFloat() / atlasHeight.toFloat(),
            u1 = (rx + width).toFloat() / atlasWidth.toFloat(),
            v1 = (ry + height).toFloat() / atlasHeight.toFloat()
        )
    }

    fun reset() {
        cursorX = 0
        cursorY = 0
        shelfHeight = 0
        usedPixels = 0L
    }
}
