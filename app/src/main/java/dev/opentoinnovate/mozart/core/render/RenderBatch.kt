package dev.opentoinnovate.mozart.core.render

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Zero-allocation instanced GLES 3.0 geometry batcher.
 *
 * Emits at most:
 * - 1 draw call for SDF rounded rectangles (cards, pills, borders, shadows, scrims)
 * - 1 draw call for RGBA8 icon quads
 * - 1 draw call for R8 text glyph/string quads
 */
class RenderBatch(
    private val maxRects: Int = 512,
    private val maxQuads: Int = 1024
) {
    private val rectFloats = FloatArray(maxRects * FLOATS_PER_INSTANCE)
    private val iconFloats = FloatArray(maxQuads * FLOATS_PER_INSTANCE)
    private val textFloats = FloatArray(maxQuads * FLOATS_PER_INSTANCE)

    private val rectBuffer: FloatBuffer = allocateDirectFloatBuffer(maxRects * FLOATS_PER_INSTANCE)
    private val iconBuffer: FloatBuffer = allocateDirectFloatBuffer(maxQuads * FLOATS_PER_INSTANCE)
    private val textBuffer: FloatBuffer = allocateDirectFloatBuffer(maxQuads * FLOATS_PER_INSTANCE)

    private var rectCount = 0
    private var iconCount = 0
    private var textCount = 0

    private var sdfProgram = 0
    private var sdfViewportLoc = -1
    private var sdfVao = 0
    private var sdfInstanceVbo = 0

    private var quadProgram = 0
    private var quadViewportLoc = -1
    private var quadSamplerLoc = -1
    private var quadVao = 0
    private var quadInstanceVbo = 0

    private var unitQuadVbo = 0

    fun initGl() {
        sdfProgram = Shaders.compileProgram(Shaders.SDF_RECT_VERTEX, Shaders.SDF_RECT_FRAGMENT)
        sdfViewportLoc = GLES30.glGetUniformLocation(sdfProgram, "uViewport")

        quadProgram = Shaders.compileProgram(Shaders.QUAD_VERTEX, Shaders.QUAD_FRAGMENT)
        quadViewportLoc = GLES30.glGetUniformLocation(quadProgram, "uViewport")
        quadSamplerLoc = GLES30.glGetUniformLocation(quadProgram, "uTexture")

        val unitQuad = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )
        val unitBuf = allocateDirectFloatBuffer(unitQuad.size).apply {
            put(unitQuad)
            position(0)
        }

        val buffers = IntArray(3)
        GLES30.glGenBuffers(3, buffers, 0)
        unitQuadVbo = buffers[0]
        sdfInstanceVbo = buffers[1]
        quadInstanceVbo = buffers[2]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, unitQuadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, unitQuad.size * 4, unitBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sdfInstanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            maxRects * FLOATS_PER_INSTANCE * 4,
            null,
            GLES30.GL_STREAM_DRAW
        )

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadInstanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            maxQuads * FLOATS_PER_INSTANCE * 4,
            null,
            GLES30.GL_STREAM_DRAW
        )

        val vaos = IntArray(2)
        GLES30.glGenVertexArrays(2, vaos, 0)
        sdfVao = vaos[0]
        quadVao = vaos[1]

        configureInstancedVao(sdfVao, sdfInstanceVbo)
        configureInstancedVao(quadVao, quadInstanceVbo)

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun configureInstancedVao(vao: Int, instanceVbo: Int) {
        GLES30.glBindVertexArray(vao)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, unitQuadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glVertexAttribDivisor(0, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        val strideBytes = FLOATS_PER_INSTANCE * 4
        for (slot in 1..4) {
            GLES30.glEnableVertexAttribArray(slot)
            GLES30.glVertexAttribPointer(
                slot,
                4,
                GLES30.GL_FLOAT,
                false,
                strideBytes,
                (slot - 1) * 16
            )
            GLES30.glVertexAttribDivisor(slot, 1)
        }
    }

    fun beginFrame() {
        rectCount = 0
        iconCount = 0
        textCount = 0
    }

    fun pushRect(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        cornerRadius: Float,
        borderWidth: Float,
        shadowSoftness: Float,
        fillColor: FloatArray,
        fillAlphaScale: Float = 1f,
        borderColor: FloatArray = TRANSPARENT,
        borderAlphaScale: Float = 1f
    ) {
        if (rectCount >= maxRects || w <= 0f || h <= 0f) return
        val o = rectCount * FLOATS_PER_INSTANCE
        rectFloats[o + 0] = x
        rectFloats[o + 1] = y
        rectFloats[o + 2] = w
        rectFloats[o + 3] = h
        rectFloats[o + 4] = cornerRadius
        rectFloats[o + 5] = borderWidth
        rectFloats[o + 6] = shadowSoftness
        rectFloats[o + 7] = 0f
        rectFloats[o + 8] = fillColor[0]
        rectFloats[o + 9] = fillColor[1]
        rectFloats[o + 10] = fillColor[2]
        rectFloats[o + 11] = fillColor[3] * fillAlphaScale
        rectFloats[o + 12] = borderColor[0]
        rectFloats[o + 13] = borderColor[1]
        rectFloats[o + 14] = borderColor[2]
        rectFloats[o + 15] = borderColor[3] * borderAlphaScale
        rectCount++
    }

    fun pushIconQuad(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        u0: Float,
        v0: Float,
        u1: Float,
        v1: Float,
        cornerRadius: Float,
        alpha: Float = 1f
    ) {
        if (iconCount >= maxQuads || w <= 0f || h <= 0f || alpha <= 0.002f) return
        val o = iconCount * FLOATS_PER_INSTANCE
        iconFloats[o + 0] = x
        iconFloats[o + 1] = y
        iconFloats[o + 2] = w
        iconFloats[o + 3] = h
        iconFloats[o + 4] = u0
        iconFloats[o + 5] = v0
        iconFloats[o + 6] = u1
        iconFloats[o + 7] = v1
        iconFloats[o + 8] = 1f
        iconFloats[o + 9] = 1f
        iconFloats[o + 10] = 1f
        iconFloats[o + 11] = alpha
        iconFloats[o + 12] = cornerRadius
        iconFloats[o + 13] = 0f // mode 0: RGBA icon
        iconFloats[o + 14] = 0f
        iconFloats[o + 15] = 0f
        iconCount++
    }

    fun pushTextQuad(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        u0: Float,
        v0: Float,
        u1: Float,
        v1: Float,
        color: FloatArray,
        alphaScale: Float = 1f
    ) {
        if (textCount >= maxQuads || w <= 0f || h <= 0f) return
        val finalAlpha = color[3] * alphaScale
        if (finalAlpha <= 0.002f) return
        val o = textCount * FLOATS_PER_INSTANCE
        textFloats[o + 0] = x
        textFloats[o + 1] = y
        textFloats[o + 2] = w
        textFloats[o + 3] = h
        textFloats[o + 4] = u0
        textFloats[o + 5] = v0
        textFloats[o + 6] = u1
        textFloats[o + 7] = v1
        textFloats[o + 8] = color[0]
        textFloats[o + 9] = color[1]
        textFloats[o + 10] = color[2]
        textFloats[o + 11] = finalAlpha
        textFloats[o + 12] = 0f
        textFloats[o + 13] = 1f // mode 1: R8 text alpha
        textFloats[o + 14] = 0f
        textFloats[o + 15] = 0f
        textCount++
    }

    fun flush(viewportWidth: Float, viewportHeight: Float, iconTextureId: Int, textTextureId: Int) {
        if (sdfProgram == 0 || quadProgram == 0) return

        if (rectCount > 0) {
            rectBuffer.clear()
            rectBuffer.put(rectFloats, 0, rectCount * FLOATS_PER_INSTANCE)
            rectBuffer.flip()

            GLES30.glUseProgram(sdfProgram)
            GLES30.glUniform2f(sdfViewportLoc, viewportWidth, viewportHeight)
            GLES30.glBindVertexArray(sdfVao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sdfInstanceVbo)
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                maxRects * FLOATS_PER_INSTANCE * 4,
                null,
                GLES30.GL_STREAM_DRAW
            )
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, rectCount * FLOATS_PER_INSTANCE * 4, rectBuffer)
            GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, rectCount)
        }

        if (iconCount > 0 && iconTextureId != 0) {
            flushQuads(
                floats = iconFloats,
                buffer = iconBuffer,
                count = iconCount,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                textureId = iconTextureId
            )
        }

        if (textCount > 0 && textTextureId != 0) {
            flushQuads(
                floats = textFloats,
                buffer = textBuffer,
                count = textCount,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                textureId = textTextureId
            )
        }

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun flushQuads(
        floats: FloatArray,
        buffer: FloatBuffer,
        count: Int,
        viewportWidth: Float,
        viewportHeight: Float,
        textureId: Int
    ) {
        buffer.clear()
        buffer.put(floats, 0, count * FLOATS_PER_INSTANCE)
        buffer.flip()

        GLES30.glUseProgram(quadProgram)
        GLES30.glUniform2f(quadViewportLoc, viewportWidth, viewportHeight)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(quadSamplerLoc, 0)
        GLES30.glBindVertexArray(quadVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadInstanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            maxQuads * FLOATS_PER_INSTANCE * 4,
            null,
            GLES30.GL_STREAM_DRAW
        )
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * FLOATS_PER_INSTANCE * 4, buffer)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
    }

    fun releaseGl() {
        val programs = intArrayOf(sdfProgram, quadProgram)
        for (p in programs) {
            if (p != 0) GLES30.glDeleteProgram(p)
        }
        val vaos = intArrayOf(sdfVao, quadVao)
        GLES30.glDeleteVertexArrays(2, vaos, 0)
        val vbos = intArrayOf(unitQuadVbo, sdfInstanceVbo, quadInstanceVbo)
        GLES30.glDeleteBuffers(3, vbos, 0)
        sdfProgram = 0
        quadProgram = 0
        sdfVao = 0
        quadVao = 0
        unitQuadVbo = 0
        sdfInstanceVbo = 0
        quadInstanceVbo = 0
    }

    companion object {
        private const val FLOATS_PER_INSTANCE = 16
        private val TRANSPARENT = floatArrayOf(0f, 0f, 0f, 0f)

        private fun allocateDirectFloatBuffer(capacity: Int): FloatBuffer =
            ByteBuffer.allocateDirect(capacity * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
    }
}
