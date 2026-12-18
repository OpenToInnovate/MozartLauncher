package dev.opentoinnovate.mozart.core.render

import android.opengl.GLES30

internal object Shaders {

    const val KINETIC_FIELD_VERTEX = """#version 300 es
layout(location = 0) in vec2 aUnitPos;

out vec2 vUv;

void main() {
    vec2 ndc = vec2(
        aUnitPos.x * 2.0 - 1.0,
        1.0 - aUnitPos.y * 2.0
    );
    gl_Position = vec4(ndc, 0.0, 1.0);
    vUv = aUnitPos;
}
"""

    const val KINETIC_FIELD_FRAGMENT = """#version 300 es
precision highp float;

in vec2 vUv;

uniform vec2 uViewport;
uniform float uScrollPhase;
uniform float uScrollEnergy;
uniform float uScrollDir;
uniform float uFocusY;
uniform float uUnlock;
uniform float uNotifHeat;
uniform vec3 uAccent;
uniform vec2 uLaunchOrigin;
uniform float uLaunchProgress;
uniform float uMotionStyle;

out vec4 fragColor;

vec3 hueShift(vec3 col, float angle) {
    vec3 k = vec3(0.57735027);
    float cosA = cos(angle);
    return col * cosA + cross(k, col) * sin(angle) + k * dot(k, col) * (1.0 - cosA);
}

void main() {
    float aspect = uViewport.x / max(uViewport.y, 1.0);
    vec2 p = vec2((vUv.x - 0.5) * aspect, vUv.y - uFocusY);

    float unlock = clamp(uUnlock, 0.0, 1.0);
    float energy = clamp(uScrollEnergy, 0.0, 1.0);
    float heat = clamp(uNotifHeat, 0.0, 1.0);

    // Base dark translucent atmospheric glass with subtle edge vignette
    float edgeDist = length((vUv - 0.5) * vec2(1.0, 1.12));
    float baseAlpha = mix(0.74, 0.54, unlock) + 0.09 * smoothstep(0.25, 0.88, edgeDist);
    vec3 baseRgb = vec3(0.036, 0.035, 0.032) * baseAlpha;

    vec3 accentGlow = mix(uAccent, vec3(1.0), 0.34 + 0.24 * heat);
    vec3 accentHot = mix(uAccent, vec3(1.0), 0.68);
    vec3 accentTwin = clamp(hueShift(uAccent, 0.85), 0.0, 1.0);
    vec3 accentTri = clamp(hueShift(uAccent, -0.75), 0.0, 1.0);

    // Optical focal lens band centered at uFocusY
    float dy = vUv.y - uFocusY;
    float focusBand = exp(-(dy * dy) / 0.048);
    vec3 glow = accentGlow * focusBand * (0.045 + 0.18 * energy);

    // Reactive VFX layer (strictly 0.0 when scrollEnergy == 0 so idle stays matte & 0 FPS)
    float vfxAlpha = focusBand * energy * 0.12;
    if (energy > 0.001) {
        int style = int(uMotionStyle + 0.5);
        if (style == 1) {
            // Aurora Ribbons: 3 flowing spectral curtains skewed by velocity
            float phase = uScrollPhase * 5.2 + uScrollDir * 0.8;
            float cur1 = 0.12 * sin(p.x * 5.8 + phase) + 0.05 * cos(p.x * 11.0 - phase * 0.7);
            float cur2 = -0.09 + 0.10 * sin(p.x * 4.4 - phase * 1.15 + 1.3);
            float cur3 = 0.08 + 0.09 * cos(p.x * 7.2 + phase * 0.9 - 0.8);
            float r1 = exp(-abs(p.y - cur1) / 0.055);
            float r2 = exp(-abs(p.y - cur2) / 0.075);
            float r3 = exp(-abs(p.y - cur3) / 0.045);
            float shimmer = 0.65 + 0.35 * sin(p.x * 42.0 + phase * 2.4 + p.y * 6.0);
            vec3 aurora = uAccent * r1 * 0.62
                + accentTwin * r2 * 0.50
                + accentHot * r3 * 0.36;
            glow += aurora * shimmer * energy * 0.92;
            vfxAlpha += (r1 + r2 + r3) * energy * 0.09;
        } else if (style == 2) {
            // Nebula Vortex: swirling logarithmic spiral & orbital resonance ring
            float r = length(p);
            float theta = (r > 0.001) ? atan(p.y, p.x) : 0.0;
            float twist = theta * 3.0 - log(r + 0.06) * 8.5 + uScrollPhase * 8.0 + uScrollDir * 1.8;
            float arm = pow(max(0.0, 0.5 + 0.5 * sin(twist)), 2.8);
            float fine = pow(max(0.0, 0.5 + 0.5 * cos(theta * 6.0 + log(r + 0.08) * 14.0 - uScrollPhase * 6.0)), 3.2);
            float haloRing = exp(-pow((r - 0.24) / 0.05, 2.0));
            float fade = exp(-r * 2.2);
            vec3 nebula = mix(uAccent, accentTwin, smoothstep(0.05, 0.42, r)) * arm * 0.78
                + accentHot * fine * 0.38
                + accentGlow * haloRing * 0.58;
            glow += nebula * fade * energy * 1.15;
            vfxAlpha += (arm * 0.5 + haloRing) * fade * energy * 0.16;
        } else if (style == 3) {
            // Prism Lattice: optical barrel-distorted perspective grid & directional scan pulse
            vec2 gp = p * (1.0 + 0.55 * dot(p, p));
            vec2 gridUv = vec2(gp.x * 7.5 + sin(uScrollPhase * 2.0) * 0.35, gp.y * 7.5 + uScrollPhase * 4.5);
            vec2 f = abs(fract(gridUv - 0.5) - 0.5);
            float lineX = exp(-f.x * 16.0);
            float lineY = exp(-f.y * 16.0);
            float nodes = exp(-(f.x * f.x + f.y * f.y) * 54.0);
            float scanY = sin(uScrollPhase * 6.5 + uScrollDir * 1.6) * 0.24;
            float scanBeam = exp(-pow((p.y - scanY) / 0.04, 2.0));
            float radialMask = exp(-length(p) * 1.45);
            vec3 prism = mix(uAccent, accentTri, 0.35) * (lineX + lineY) * 0.34
                + accentHot * nodes * 0.75
                + accentGlow * scanBeam * 0.42;
            glow += prism * radialMask * energy;
            vfxAlpha += ((lineX + lineY) * 0.2 + nodes * 0.4) * radialMask * energy * 0.15;
        } else if (style == 4) {
            // Harmonic Ripples: acoustic 3-emitter wave interference around focal point
            float phase = uScrollPhase * 11.0 + uScrollDir * 1.5;
            float w1 = sin(length(p - vec2(-0.18, 0.0)) * 26.0 - phase);
            float w2 = sin(length(p - vec2(0.18, -0.14)) * 26.0 - phase * 1.08);
            float w3 = sin(length(p - vec2(0.06, 0.18)) * 26.0 - phase * 0.92);
            float crest = pow(abs(w1 + w2 + w3) / 3.0, 2.4);
            float centerRing = exp(-pow((length(p) - 0.19) / 0.038, 2.0));
            float env = exp(-length(p) * 1.55);
            vec3 rippleCol = mix(uAccent, accentTwin, smoothstep(0.2, 0.9, crest)) * crest * 0.85
                + accentHot * centerRing * 0.55;
            glow += rippleCol * env * energy;
            vfxAlpha += (crest + centerRing * 0.5) * env * energy * 0.14;
        } else {
            // Caustic Silk (Default): volumetric caustic waves + velocity meridian + arcs
            float flowPhase = uScrollPhase * 9.0 + uScrollDir * 1.4;
            float warp = 0.45 * sin(p.x * 5.2 + flowPhase * 0.55) + 0.25 * cos(p.y * 4.1 - flowPhase * 0.35);
            float wave1 = sin(p.y * 7.5 + flowPhase + warp);
            float wave2 = cos(p.y * 13.0 - flowPhase * 1.25 + p.x * 3.8 + warp * 1.35);
            float caustic = pow(max(0.0, 0.5 + 0.5 * (wave1 * 0.6 + wave2 * 0.4)), 3.6);
            glow += mix(uAccent, accentGlow, 0.6) * caustic * energy * (0.28 + 0.58 * focusBand);

            float meridianDist = (vUv.x - 0.032) / 0.009;
            float meridianX = exp(-(meridianDist * meridianDist));
            float meridianFocus = exp(-(dy * dy) / 0.022);
            float meridianCoreDist = (vUv.x - 0.032) / 0.003;
            float meridianCore = exp(-(meridianCoreDist * meridianCoreDist)) * exp(-(dy * dy) / 0.008);
            vec3 meridianTint = mix(uAccent, accentHot, clamp(heat + energy * 0.3, 0.0, 1.0));
            glow += meridianTint * (meridianX * meridianFocus * 0.42 + meridianCore * 0.72) * energy;

            float ringDist = length(vec2(p.x + 0.16, p.y));
            float rings = sin(ringDist * 28.0 - uScrollPhase * 5.0);
            float arcMask = smoothstep(0.92, 0.995, rings) * exp(-ringDist * 1.6);
            glow += accentGlow * arcMask * energy * 0.20;
            vfxAlpha += caustic * energy * 0.12 + meridianX * meridianFocus * energy * 0.25;
        }
    }

    // Fast warp-ignition launch shockwave (strictly 0 when uLaunchProgress == 0)
    float lp = clamp(uLaunchProgress, 0.0, 1.0);
    float launchBoost = 0.0;
    if (lp > 0.001) {
        float ld = length(vec2((vUv.x - uLaunchOrigin.x) * aspect, vUv.y - uLaunchOrigin.y));
        float ringR = lp * 1.18;
        float ring = exp(-pow((ld - ringR) / 0.045, 2.0)) * (1.0 - lp * 0.72);
        float ring2 = exp(-pow((ld - ringR * 0.65) / 0.030, 2.0)) * (1.0 - lp);
        float flare = exp(-(ld * ld) / 0.016) * sin(lp * 3.14159);
        launchBoost = ring * 0.85 + ring2 * 0.50 + flare * 0.95;
        glow += accentHot * launchBoost;
    }

    float outAlpha = clamp(
        baseAlpha + vfxAlpha + launchBoost * 0.35,
        0.0,
        0.94
    );
    vec3 finalRgb = clamp(baseRgb + glow * 0.82, vec3(0.0), vec3(1.0));
    fragColor = vec4(finalRgb, outAlpha);
}
"""

    const val SDF_RECT_VERTEX = """#version 300 es
layout(location = 0) in vec2 aUnitPos;
layout(location = 1) in vec4 aRect;        // x, y, w, h (px, top-left origin)
layout(location = 2) in vec4 aParams;      // cornerRadius, borderWidth, shadowSoftness, mode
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
    float mode = vParams.w;

    // Mode 2: GPU SDF Padlock Icon (vFillColor = lock tint, vBorderColor = optional circle backing)
    if (mode >= 1.5 && mode < 2.5) {
        float s = max(min(vHalfSize.x, vHalfSize.y), 1.0);
        vec2 p = vLocalPos / s;

        float bgD = (length(p) - 0.96) * s;
        float bgAa = max(fwidth(bgD), 0.75);
        float bgMask = 1.0 - smoothstep(-bgAa * 0.5, bgAa * 0.5, bgD);
        vec4 bgCol = vec4(vBorderColor.rgb * vBorderColor.a, vBorderColor.a) * bgMask;

        // Shackle arch above center (y negative is up) + straight vertical legs into body
        float shackleArc = abs(length(vec2(p.x, min(p.y + 0.14, 0.0))) - 0.22) - 0.062;
        float shackleD = max(shackleArc, p.y - 0.02);

        // Rounded padlock body with keyhole cutout
        float bodyD = sdRoundedBox(p - vec2(0.0, 0.22), vec2(0.34, 0.25), 0.075);
        float khTop = length(p - vec2(0.0, 0.19)) - 0.068;
        float khBot = sdRoundedBox(p - vec2(0.0, 0.27), vec2(0.030, 0.082), 0.018);
        float keyholeD = min(khTop, khBot);

        float lockPx = max(min(shackleD, bodyD), -keyholeD) * s;
        float lockAa = max(fwidth(lockPx), 0.75);
        float lockMask = 1.0 - smoothstep(-lockAa * 0.5, lockAa * 0.5, lockPx);
        vec4 fgCol = vec4(vFillColor.rgb * vFillColor.a, vFillColor.a) * lockMask;

        fragColor = fgCol + bgCol * (1.0 - fgCol.a);
        if (fragColor.a < 0.002) discard;
        return;
    }

    // Mode 3: GPU SDF Settings Gear Icon (vParams.x = rotation rad, vFillColor = gear tint, vBorderColor = backing)
    if (mode >= 2.5 && mode < 3.5) {
        float s = max(min(vHalfSize.x, vHalfSize.y), 1.0);
        vec2 p = vLocalPos / s;

        float bgD = (length(p) - 0.96) * s;
        float bgAa = max(fwidth(bgD), 0.75);
        float bgMask = 1.0 - smoothstep(-bgAa * 0.5, bgAa * 0.5, bgD);
        vec4 bgCol = vec4(vBorderColor.rgb * vBorderColor.a, vBorderColor.a) * bgMask;

        float rot = vParams.x;
        float c = cos(rot);
        float si = sin(rot);
        vec2 rp = vec2(c * p.x - si * p.y, si * p.x + c * p.y);
        float r = length(rp);
        float angle = (r > 0.001) ? atan(rp.y, rp.x) : 0.0;
        float teeth = smoothstep(-0.35, 0.35, cos(8.0 * angle));
        float rProfile = 0.48 + 0.16 * teeth;
        float gearPx = max(r - rProfile, 0.19 - r) * s;
        float gearAa = max(fwidth(gearPx), 0.75);
        float gearMask = 1.0 - smoothstep(-gearAa * 0.5, gearAa * 0.5, gearPx);
        vec4 fgCol = vec4(vFillColor.rgb * vFillColor.a, vFillColor.a) * gearMask;

        fragColor = fgCol + bgCol * (1.0 - fgCol.a);
        if (fragColor.a < 0.002) discard;
        return;
    }

    // Mode 4: GPU SDF Camera Icon (vFillColor = camera tint, vBorderColor = optional circle backing)
    if (mode >= 3.5) {
        float s = max(min(vHalfSize.x, vHalfSize.y), 1.0);
        vec2 p = vLocalPos / s;

        float bgD = (length(p) - 0.96) * s;
        float bgAa = max(fwidth(bgD), 0.75);
        float bgMask = 1.0 - smoothstep(-bgAa * 0.5, bgAa * 0.5, bgD);
        vec4 bgCol = vec4(vBorderColor.rgb * vBorderColor.a, vBorderColor.a) * bgMask;

        float bodyD = sdRoundedBox(p - vec2(0.0, 0.06), vec2(0.42, 0.27), 0.085);
        float prismD = sdRoundedBox(p - vec2(0.0, -0.22), vec2(0.17, 0.09), 0.045);
        float lensOuter = length(p - vec2(0.0, 0.06)) - 0.175;
        float lensInner = length(p - vec2(0.0, 0.06)) - 0.085;
        float flashDot = length(p - vec2(0.26, -0.09)) - 0.042;

        float camPx = min(max(max(min(bodyD, prismD), -lensOuter), -flashDot), lensInner) * s;
        float camAa = max(fwidth(camPx), 0.75);
        float camMask = 1.0 - smoothstep(-camAa * 0.5, camAa * 0.5, camPx);
        vec4 fgCol = vec4(vFillColor.rgb * vFillColor.a, vFillColor.a) * camMask;

        fragColor = fgCol + bgCol * (1.0 - fgCol.a);
        if (fragColor.a < 0.002) discard;
        return;
    }

    float d = sdRoundedBox(vLocalPos, vHalfSize, vParams.x);
    float aa = max(fwidth(d), 0.75);

    float fillMask = 1.0 - smoothstep(-aa * 0.5, aa * 0.5, d);

    float borderW = vParams.y;
    float borderMask = 0.0;
    float rimLight = 0.0;
    vec3 effFillRgb = vFillColor.rgb;
    vec4 effBorderColor = vBorderColor;

    if (mode >= 0.5) {
        // Mode 1: Velvety borderless notification ribbon with top-left specular whisper
        float sheenY = clamp(0.5 - vLocalPos.y / max(vHalfSize.y * 2.0, 1.0), 0.0, 1.0);
        effFillRgb *= (0.90 + 0.22 * pow(sheenY, 1.45));
        vec2 grad = vec2(dFdx(d), dFdy(d));
        float gLen = length(grad);
        vec2 nrm = (gLen > 0.0001) ? (grad / gLen) : vec2(0.0, -1.0);
        rimLight = pow(max(dot(nrm, normalize(vec2(-0.55, -0.83))), 0.0), 2.2);
        float innerRim = smoothstep(-3.0, 0.0, d) * rimLight * 0.24;
        effFillRgb = clamp(effFillRgb + vBorderColor.rgb * innerRim, 0.0, 1.0);
        effBorderColor.rgb = clamp(effBorderColor.rgb * (0.85 + 0.65 * rimLight), 0.0, 1.0);
        effBorderColor.a = clamp(effBorderColor.a * (0.78 + 0.22 * rimLight), 0.0, 1.0);
    }

    if (borderW > 0.0 && effBorderColor.a > 0.001) {
        float innerMask = 1.0 - smoothstep(-borderW - aa * 0.5, -borderW + aa * 0.5, d);
        borderMask = clamp(fillMask - innerMask, 0.0, 1.0);
    }

    float shadowSoftness = vParams.z;
    float shadowAlpha = 0.0;
    if (shadowSoftness > 0.1 && d > -aa) {
        float sd = max(d, 0.0);
        float shadowBoost = (mode >= 0.5) ? 0.34 : 0.26;
        shadowAlpha = exp(-sd * sd / (2.0 * shadowSoftness * shadowSoftness * 0.25)) * shadowBoost * (1.0 - fillMask);
    }

    // Premultiplied alpha composition: shadow underneath, then fill, then hairline border
    vec3 fillRgb = effFillRgb * vFillColor.a;
    vec4 base = vec4(fillRgb, vFillColor.a) * fillMask;

    vec3 borderRgb = effBorderColor.rgb * effBorderColor.a;
    vec4 border = vec4(borderRgb, effBorderColor.a) * borderMask;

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
    float alpha = sampleVal.a * vTint.a * clipMask;
    if (alpha < 0.002) discard;
    vec3 rgb = sampleVal.rgb * vTint.rgb * vTint.a * clipMask;
    fragColor = vec4(rgb, alpha);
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
