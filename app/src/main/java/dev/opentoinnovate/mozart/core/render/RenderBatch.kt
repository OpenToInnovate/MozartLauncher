package dev.opentoinnovate.mozart.core.render

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Zero-allocation instanced GLES 3.0 geometry batcher with two explicit Z-layers:
 * 1. Base layer (scrims, list rows, cards, app icons, labels)
 * 2. Overlay layer (wave bubble, modal pop-up scrim/card/icons/labels)
 */
class RenderBatch(
    private val maxRects: Int = 512,
    private val maxQuads: Int = 1024,
    private val maxOverlayRects: Int = 64,
    private val maxOverlayQuads: Int = 128
) {
    private val rectFloats = FloatArray(maxRects * FLOATS_PER_INSTANCE)
    private val iconFloats = FloatArray(maxQuads * FLOATS_PER_INSTANCE)
    private val textFloats = FloatArray(maxQuads * FLOATS_PER_INSTANCE)

    private val overlayRectFloats = FloatArray(maxOverlayRects * FLOATS_PER_INSTANCE)
    private val overlayIconFloats = FloatArray(maxOverlayQuads * FLOATS_PER_INSTANCE)
    private val overlayTextFloats = FloatArray(maxOverlayQuads * FLOATS_PER_INSTANCE)

    private val rectBuffer: FloatBuffer = allocateDirectFloatBuffer(maxRects * FLOATS_PER_INSTANCE)
    private val iconBuffer: FloatBuffer = allocateDirectFloatBuffer(maxQuads * FLOATS_PER_INSTANCE)
    private val textBuffer: FloatBuffer = allocateDirectFloatBuffer(maxQuads * FLOATS_PER_INSTANCE)

    private val overlayRectBuffer: FloatBuffer = allocateDirectFloatBuffer(maxOverlayRects * FLOATS_PER_INSTANCE)
    private val overlayIconBuffer: FloatBuffer = allocateDirectFloatBuffer(maxOverlayQuads * FLOATS_PER_INSTANCE)
    private val overlayTextBuffer: FloatBuffer = allocateDirectFloatBuffer(maxOverlayQuads * FLOATS_PER_INSTANCE)

    private var rectCount = 0
    private var iconCount = 0
    private var textCount = 0
    private var overlayRectCount = 0
    private var overlayIconCount = 0
    private var overlayTextCount = 0
    private var inOverlay = false

    private var kineticProgram = 0
    private var kineticVao = 0
    private var kineticViewportLoc = -1
    private var kineticScrollPhaseLoc = -1
    private var kineticScrollEnergyLoc = -1
    private var kineticScrollDirLoc = -1
    private var kineticFocusYLoc = -1
    private var kineticUnlockLoc = -1
    private var kineticNotifHeatLoc = -1
    private var kineticAccentLoc = -1
    private var kineticLaunchOriginLoc = -1
    private var kineticLaunchProgressLoc = -1
    private var kineticMotionStyleLoc = -1

    private var kfScrollPhase = 0f
    private var kfScrollEnergy = 0f
    private var kfScrollDir = 0f
    private var kfFocusY = 0.38f
    private var kfUnlock = 1f
    private var kfNotifHeat = 0f
    private var kfAccentR = 0.89f
    private var kfAccentG = 0.71f
    private var kfAccentB = 0.46f
    private var kfLaunchOriginX = 0.5f
    private var kfLaunchOriginY = 0.5f
    private var kfLaunchProgress = 0f
    private var kfMotionStyle = 0f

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
        kineticProgram = Shaders.compileProgram(Shaders.KINETIC_FIELD_VERTEX, Shaders.KINETIC_FIELD_FRAGMENT)
        kineticViewportLoc = GLES30.glGetUniformLocation(kineticProgram, "uViewport")
        kineticScrollPhaseLoc = GLES30.glGetUniformLocation(kineticProgram, "uScrollPhase")
        kineticScrollEnergyLoc = GLES30.glGetUniformLocation(kineticProgram, "uScrollEnergy")
        kineticScrollDirLoc = GLES30.glGetUniformLocation(kineticProgram, "uScrollDir")
        kineticFocusYLoc = GLES30.glGetUniformLocation(kineticProgram, "uFocusY")
        kineticUnlockLoc = GLES30.glGetUniformLocation(kineticProgram, "uUnlock")
        kineticNotifHeatLoc = GLES30.glGetUniformLocation(kineticProgram, "uNotifHeat")
        kineticAccentLoc = GLES30.glGetUniformLocation(kineticProgram, "uAccent")
        kineticLaunchOriginLoc = GLES30.glGetUniformLocation(kineticProgram, "uLaunchOrigin")
        kineticLaunchProgressLoc = GLES30.glGetUniformLocation(kineticProgram, "uLaunchProgress")
        kineticMotionStyleLoc = GLES30.glGetUniformLocation(kineticProgram, "uMotionStyle")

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

        val vaos = IntArray(3)
        GLES30.glGenVertexArrays(3, vaos, 0)
        sdfVao = vaos[0]
        quadVao = vaos[1]
        kineticVao = vaos[2]

        configureInstancedVao(sdfVao, sdfInstanceVbo)
        configureInstancedVao(quadVao, quadInstanceVbo)

        GLES30.glBindVertexArray(kineticVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, unitQuadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glVertexAttribDivisor(0, 0)

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun setKineticField(
        scrollPhase: Float,
        scrollEnergy: Float,
        scrollDir: Float,
        focusY: Float,
        unlock: Float,
        notifHeat: Float,
        accent: FloatArray,
        launchOriginX: Float = 0.5f,
        launchOriginY: Float = 0.5f,
        launchProgress: Float = 0f,
        motionStyle: Float = 0f
    ) {
        kfScrollPhase = scrollPhase
        kfScrollEnergy = scrollEnergy
        kfScrollDir = scrollDir
        kfFocusY = focusY
        kfUnlock = unlock
        kfNotifHeat = notifHeat
        kfAccentR = accent[0]
        kfAccentG = accent[1]
        kfAccentB = accent[2]
        kfLaunchOriginX = launchOriginX
        kfLaunchOriginY = launchOriginY
        kfLaunchProgress = launchProgress
        kfMotionStyle = motionStyle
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
        overlayRectCount = 0
        overlayIconCount = 0
        overlayTextCount = 0
        inOverlay = false
    }

    fun beginOverlay() {
        inOverlay = true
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
        borderAlphaScale: Float = 1f,
        mode: Float = 0f
    ) {
        if (w <= 0f || h <= 0f) return
        val floats: FloatArray
        val idx: Int
        if (inOverlay) {
            if (overlayRectCount >= maxOverlayRects) return
            floats = overlayRectFloats
            idx = overlayRectCount++
        } else {
            if (rectCount >= maxRects) return
            floats = rectFloats
            idx = rectCount++
        }
        val o = idx * FLOATS_PER_INSTANCE
        floats[o + 0] = x
        floats[o + 1] = y
        floats[o + 2] = w
        floats[o + 3] = h
        floats[o + 4] = cornerRadius
        floats[o + 5] = borderWidth
        floats[o + 6] = shadowSoftness
        floats[o + 7] = mode
        floats[o + 8] = fillColor[0]
        floats[o + 9] = fillColor[1]
        floats[o + 10] = fillColor[2]
        floats[o + 11] = fillColor[3] * fillAlphaScale
        floats[o + 12] = borderColor[0]
        floats[o + 13] = borderColor[1]
        floats[o + 14] = borderColor[2]
        floats[o + 15] = borderColor[3] * borderAlphaScale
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
        if (w <= 0f || h <= 0f || alpha <= 0.002f) return
        val floats: FloatArray
        val idx: Int
        if (inOverlay) {
            if (overlayIconCount >= maxOverlayQuads) return
            floats = overlayIconFloats
            idx = overlayIconCount++
        } else {
            if (iconCount >= maxQuads) return
            floats = iconFloats
            idx = iconCount++
        }
        val o = idx * FLOATS_PER_INSTANCE
        floats[o + 0] = x
        floats[o + 1] = y
        floats[o + 2] = w
        floats[o + 3] = h
        floats[o + 4] = u0
        floats[o + 5] = v0
        floats[o + 6] = u1
        floats[o + 7] = v1
        floats[o + 8] = 1f
        floats[o + 9] = 1f
        floats[o + 10] = 1f
        floats[o + 11] = alpha
        floats[o + 12] = cornerRadius
        floats[o + 13] = 0f
        floats[o + 14] = 0f
        floats[o + 15] = 0f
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
        if (w <= 0f || h <= 0f) return
        val finalAlpha = color[3] * alphaScale
        if (finalAlpha <= 0.002f) return
        val floats: FloatArray
        val idx: Int
        if (inOverlay) {
            if (overlayTextCount >= maxOverlayQuads) return
            floats = overlayTextFloats
            idx = overlayTextCount++
        } else {
            if (textCount >= maxQuads) return
            floats = textFloats
            idx = textCount++
        }
        val o = idx * FLOATS_PER_INSTANCE
        floats[o + 0] = x
        floats[o + 1] = y
        floats[o + 2] = w
        floats[o + 3] = h
        floats[o + 4] = u0
        floats[o + 5] = v0
        floats[o + 6] = u1
        floats[o + 7] = v1
        floats[o + 8] = color[0]
        floats[o + 9] = color[1]
        floats[o + 10] = color[2]
        floats[o + 11] = finalAlpha
        floats[o + 12] = 0f
        floats[o + 13] = 1f
        floats[o + 14] = 0f
        floats[o + 15] = 0f
    }

    fun flush(viewportWidth: Float, viewportHeight: Float, iconTextureId: Int, textTextureId: Int) {
        if (sdfProgram == 0 || quadProgram == 0) return

        if (kineticProgram != 0) {
            GLES30.glUseProgram(kineticProgram)
            GLES30.glUniform2f(kineticViewportLoc, viewportWidth, viewportHeight)
            GLES30.glUniform1f(kineticScrollPhaseLoc, kfScrollPhase)
            GLES30.glUniform1f(kineticScrollEnergyLoc, kfScrollEnergy)
            GLES30.glUniform1f(kineticScrollDirLoc, kfScrollDir)
            GLES30.glUniform1f(kineticFocusYLoc, kfFocusY)
            GLES30.glUniform1f(kineticUnlockLoc, kfUnlock)
            GLES30.glUniform1f(kineticNotifHeatLoc, kfNotifHeat)
            GLES30.glUniform3f(kineticAccentLoc, kfAccentR, kfAccentG, kfAccentB)
            GLES30.glUniform2f(kineticLaunchOriginLoc, kfLaunchOriginX, kfLaunchOriginY)
            GLES30.glUniform1f(kineticLaunchProgressLoc, kfLaunchProgress)
            GLES30.glUniform1f(kineticMotionStyleLoc, kfMotionStyle)
            GLES30.glBindVertexArray(kineticVao)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        // Base layer
        flushLayer(
            rects = rectFloats,
            rectBuf = rectBuffer,
            rCount = rectCount,
            icons = iconFloats,
            iconBuf = iconBuffer,
            iCount = iconCount,
            texts = textFloats,
            textBuf = textBuffer,
            tCount = textCount,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            iconTextureId = iconTextureId,
            textTextureId = textTextureId
        )

        // Overlay layer (rendered strictly on top of all base icons and labels)
        if (overlayRectCount > 0 || overlayIconCount > 0 || overlayTextCount > 0) {
            flushLayer(
                rects = overlayRectFloats,
                rectBuf = overlayRectBuffer,
                rCount = overlayRectCount,
                icons = overlayIconFloats,
                iconBuf = overlayIconBuffer,
                iCount = overlayIconCount,
                texts = overlayTextFloats,
                textBuf = overlayTextBuffer,
                tCount = overlayTextCount,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                iconTextureId = iconTextureId,
                textTextureId = textTextureId
            )
        }

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun flushLayer(
        rects: FloatArray,
        rectBuf: FloatBuffer,
        rCount: Int,
        icons: FloatArray,
        iconBuf: FloatBuffer,
        iCount: Int,
        texts: FloatArray,
        textBuf: FloatBuffer,
        tCount: Int,
        viewportWidth: Float,
        viewportHeight: Float,
        iconTextureId: Int,
        textTextureId: Int
    ) {
        if (rCount > 0) {
            rectBuf.clear()
            rectBuf.put(rects, 0, rCount * FLOATS_PER_INSTANCE)
            rectBuf.flip()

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
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, rCount * FLOATS_PER_INSTANCE * 4, rectBuf)
            GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, rCount)
        }

        if (iCount > 0 && iconTextureId != 0) {
            flushQuads(icons, iconBuf, iCount, viewportWidth, viewportHeight, iconTextureId)
        }

        if (tCount > 0 && textTextureId != 0) {
            flushQuads(texts, textBuf, tCount, viewportWidth, viewportHeight, textTextureId)
        }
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
        val programs = intArrayOf(kineticProgram, sdfProgram, quadProgram)
        for (p in programs) {
            if (p != 0) GLES30.glDeleteProgram(p)
        }
        val vaos = intArrayOf(sdfVao, quadVao, kineticVao)
        GLES30.glDeleteVertexArrays(3, vaos, 0)
        val vbos = intArrayOf(unitQuadVbo, sdfInstanceVbo, quadInstanceVbo)
        GLES30.glDeleteBuffers(3, vbos, 0)
        kineticProgram = 0
        sdfProgram = 0
        quadProgram = 0
        kineticVao = 0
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
