package app.homing.ui.glass

/*
 * The glass is the one from Filex: a lens that's flat in the middle and curved at the edge, so that's where
 * it bends what's behind it, with light along its edge and a soft shadow. Homing adds light that follows the
 * phone's tilt, coloured halos, and glass over a live map.
 */

/** A little noise, so that soft light doesn't show steps. */
private const val GRAIN = """
half grain(float2 p) { return half((fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 160.0); }
"""

/** Soft light in Homing's colours, for the glass to catch. */
private const val ROOM = GRAIN + """
uniform float2 room;
uniform float drift;
layout(color) uniform half4 back;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

half3 behind(float2 p) {
    float unit = max(room.x, room.y * 0.55);
    float2 u = (p - room * 0.5) / unit;
    float2 e = room * 0.5 / unit;
    float t = drift * 6.28318;
    float2 a = u - float2(-e.x * 0.85 + 0.10 * sin(t), -e.y * 0.92 + 0.06 * cos(t));
    float2 b = u - float2(e.x * 0.95 + 0.08 * cos(t), -e.y * 0.18 + 0.10 * sin(t));
    float2 c = u - float2(e.x * 0.45 - 0.12 * sin(t), e.y * 1.02);
    float2 d = u - float2(-e.x * 1.00, e.y * 0.42 + 0.12 * cos(t));
    half3 k = back.rgb;
    k = mix(k, c3.rgb, half(exp(-dot(d, d) * 7.0) * 0.15));
    k = mix(k, c2.rgb, half(exp(-dot(b, b) * 6.0) * 0.24));
    k = mix(k, c0.rgb, half(exp(-dot(a, a) * 5.0) * 0.30));
    k = mix(k, c1.rgb, half(exp(-dot(c, c) * 6.0) * 0.26));
    return k;
}
"""

internal const val BACKGROUND = ROOM + """
half4 main(float2 p) { return half4(behind(p) + grain(p), 1.0); }
"""

/** One piece of glass. behindAt is what's under it at some place, in the glass's own pixels. */
private const val PIECE = """
uniform float2 size;
uniform float bow;
uniform float dp;
uniform float2 sun;
uniform float soft;
uniform float gain;
layout(color) uniform half4 tint;
layout(color) uniform half4 halo;

// How far outside the edge a point is. Corners start gently (soft is over 2), and not all at once like a
// circle's, except where the whole end is round.
float outside(float2 p) {
    float2 q = abs(p - size * 0.5) - size * 0.5 + bow;
    float2 m = max(q, 0.0);
    return pow(pow(m.x, soft) + pow(m.y, soft), 1.0 / soft) + min(max(q.x, q.y), 0.0) - bow;
}

half4 glass(float2 p) {
    float d = outside(p);
    // A soft shadow, a bit lower than the glass, and coloured light around the ones that glow.
    float s = max(outside(p - float2(0.0, 4.0 * dp)), 0.0) / (11.0 * dp);
    half dim = half(0.34 * exp(-s * s * 2.0));
    float g = max(d, 0.0) / (13.0 * dp);
    half glow = halo.a * half(exp(-g * g * 2.0));
    half4 under = half4(halo.rgb * glow, glow + dim * (1.0 - glow));
    if (d > 1.0) return under;
    // The way to the nearest edge.
    float2 q = abs(p - size * 0.5) - size * 0.5 + bow;
    float2 n = q.x > 0.0 && q.y > 0.0 ? normalize(pow(q, float2(soft - 1.0))) : q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
    n *= sign(p - size * 0.5);
    // Flat in the middle and curved at the edge, so that's where it bends what's behind it.
    float curve = min(15.0 * dp, min(size.x, size.y) * 0.5);
    float h = clamp(1.0 + d / curve, 0.0, 1.0);
    float bend = (1.0 - sqrt(max(1.0 - h * h, 0.0))) * curve * 1.9;
    half3 k = half3(behindAt(p - n * bend * 0.92).r, behindAt(p - n * bend).g, behindAt(p - n * bend * 1.08).b);
    // A dark map would hardly show through: glass over it lets more light in, the most where it curves.
    k *= half(gain * (1.0 + 0.35 * (gain - 1.0) * h * h));
    half grey = dot(k, half3(0.3, 0.59, 0.11));
    // The curved part gathers light.
    k = mix(half3(grey), k, half(1.35 + 0.5 * h * h));
    k += (k - half3(grey) * 0.5) * half(0.5 * h * h * h) * (1.0 - tint.a);
    k = mix(k, tint.rgb, tint.a);
    k += half(0.035 * (1.0 - p.y / size.y));
    // Light runs along the edge that faces it, and comes out again on the other side.
    float along = dot(n, sun);
    float lit = along > 0.0 ? along * along : along * along * 0.55;
    float l = (d + 0.9 * dp) / (0.75 * dp);
    float line = exp(-l * l);
    k += half(line * (0.10 + 0.62 * lit) * 0.75);
    k += half(exp(d / (5.0 * dp)) * lit * 0.12);
    half cover = half(clamp(0.5 - d, 0.0, 1.0));
    k = clamp(k + grain(p), half3(0.0), half3(1.0));
    return half4(k * cover, cover) + under * (1.0 - cover);
}
"""

/** Over the soft light, which it can work out by itself, so nothing has to be drawn twice. */
internal const val OVER_LIGHT = ROOM + "uniform float2 at;\nhalf3 behindAt(float2 p) { return behind(p + at); }\n" + PIECE + """
half4 main(float2 p) { return glass(p); }
"""

/** Over anything else, such as the map. That comes in blurred, with some to spare all around. */
internal const val OVER_ALL = GRAIN + """
uniform shader content;
uniform float spare;
half3 behindAt(float2 p) { return content.eval(p + spare).rgb; }
""" + PIECE + """
half4 main(float2 p) { return glass(p - spare); }
"""
