package dev.opentoinnovate.mozart.core.render

import android.opengl.GLES30

internal object Shaders {

    const val SDF_RECT_VERTEX = """#version 300 es
layout(location = 0) in vec2 aUnitPos;
layout(location = 1) in vec4 aRect;        // x, y, w, h (px, top-left origin)
layout(location = 2) in vec4 aParams;      // cornerRadius, borderWidth, shadowSoftness, reserved
layout(location = 3) in vec4 aFillColor;   // straight RGBA
layout(location = 4) in vec4 aBorderColor; // straight RGBA

uniform vec2 uViewport;

out vec2 vLocalPos;
out vec2 vHalfSize;
out vec4 vParams;
out vec4 vFillColor;
out vec4 vBorderColor;

void main() {
    vec2 halfSize = aRect.zw * 0.5;
    vec2 center = aRect.xy + halfSize;
    float expand = aParams.z + 1.5;
    vec2 localOffset = (aUnitPos - 0.5) * (aRect.zw + expand * 2.0);
    vec2 pxPos = center + localOffset;

    vec2 ndc = vec2(
        (pxPos.x / uViewport.x) * 2.0 - 1.0,
        1.0 - (pxPos.y / uViewport.y) * 2.0
    );

    gl_Position = vec4(ndc, 0.0, 1.0);
    vLocalPos = localOffset;
    vHalfSize = halfSize;
    vParams = aParams;
    vFillColor = aFillColor;
    vBorderColor = aBorderColor;
}
"""

    const val SDF_RECT_FRAGMENT = """#version 300 es
precision highp float;

in vec2 vLocalPos;
in vec2 vHalfSize;
in vec4 vParams;
in vec4 vFillColor;
in vec4 vBorderColor;

out vec4 fragColor;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    float rr = min(r, min(b.x, b.y));
    vec2 q = abs(p) - (b - vec2(rr));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rr;
}

void main() {
    float d = sdRoundedBox(vLocalPos, vHalfSize, vParams.x);
    float aa = max(fwidth(d), 0.75);

    float fillMask = 1.0 - smoothstep(-aa * 0.5, aa * 0.5, d);

    float borderW = vParams.y;
    float borderMask = 0.0;
    if (borderW > 0.0 && vBorderColor.a > 0.001) {
        float innerMask = 1.0 - smoothstep(-borderW - aa * 0.5, -borderW + aa * 0.5, d);
        borderMask = clamp(fillMask - innerMask, 0.0, 1.0);
    }

    float shadowSoftness = vParams.z;
    float shadowAlpha = 0.0;
    if (shadowSoftness > 0.1 && d > -aa) {
        float sd = max(d, 0.0);
        shadowAlpha = exp(-sd * sd / (2.0 * shadowSoftness * shadowSoftness * 0.25)) * 0.26 * (1.0 - fillMask);
    }

    // Premultiplied alpha composition: shadow underneath, then fill, then hairline border
    vec3 fillRgb = vFillColor.rgb * vFillColor.a;
    vec4 base = vec4(fillRgb, vFillColor.a) * fillMask;

    vec3 borderRgb = vBorderColor.rgb * vBorderColor.a;
    vec4 border = vec4(borderRgb, vBorderColor.a) * borderMask;

    // Source-over border on fill
    vec4 shape = border + base * (1.0 - border.a);
    vec4 shadow = vec4(0.0, 0.0, 0.0, shadowAlpha);

    fragColor = shape + shadow * (1.0 - shape.a);
    if (fragColor.a < 0.002) discard;
}
"""

    const val QUAD_VERTEX = """#version 300 es
layout(location = 0) in vec2 aUnitPos;
layout(location = 1) in vec4 aRect;          // x, y, w, h
layout(location = 2) in vec4 aUv;            // u0, v0, u1, v1
layout(location = 3) in vec4 aTint;          // straight RGBA
layout(location = 4) in vec4 aCornerAndMode; // cornerRadius, mode (0=RGBA icon, 1=R8 text), 0, 0

uniform vec2 uViewport;

out vec2 vUv;
out vec2 vLocalPos;
out vec2 vHalfSize;
out vec4 vTint;
out vec2 vCornerAndMode;

void main() {
    vec2 halfSize = aRect.zw * 0.5;
    vec2 center = aRect.xy + halfSize;
    vec2 localOffset = (aUnitPos - 0.5) * aRect.zw;
    vec2 pxPos = center + localOffset;

    vec2 ndc = vec2(
        (pxPos.x / uViewport.x) * 2.0 - 1.0,
        1.0 - (pxPos.y / uViewport.y) * 2.0
    );

    gl_Position = vec4(ndc, 0.0, 1.0);
    vUv = mix(aUv.xy, aUv.zw, aUnitPos);
    vLocalPos = localOffset;
    vHalfSize = halfSize;
    vTint = aTint;
    vCornerAndMode = aCornerAndMode.xy;
}
"""

    const val QUAD_FRAGMENT = """#version 300 es
precision highp float;

in vec2 vUv;
in vec2 vLocalPos;
in vec2 vHalfSize;
in vec4 vTint;
in vec2 vCornerAndMode;

uniform sampler2D uTexture;

out vec4 fragColor;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    float rr = min(r, min(b.x, b.y));
    vec2 q = abs(p) - (b - vec2(rr));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rr;
}

void main() {
    float clipMask = 1.0;
    if (vCornerAndMode.x > 0.0) {
        float d = sdRoundedBox(vLocalPos, vHalfSize, vCornerAndMode.x);
        float aa = max(fwidth(d), 0.75);
        clipMask = 1.0 - smoothstep(-aa * 0.5, aa * 0.5, d);
        if (clipMask < 0.002) discard;
    }

    vec4 sampleVal = texture(uTexture, vUv);
    if (vCornerAndMode.y > 0.5) {
        // R8 text alpha atlas
        float alpha = sampleVal.r * vTint.a * clipMask;
        if (alpha < 0.002) discard;
        fragColor = vec4(vTint.rgb * alpha, alpha);
    } else {
        // Android ARGB_8888 bitmap pixels uploaded into RGBA8 are already premultiplied
        float alpha = sampleVal.a * vTint.a * clipMask;
        if (alpha < 0.002) discard;
        vec3 rgb = sampleVal.rgb * vTint.rgb * vTint.a * clipMask;
        fragColor = vec4(rgb, alpha);
    }
}
"""

    fun compileProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)

        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("Program link failed: $log")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Shader compile failed: $log")
        }
        return shader
    }
}
