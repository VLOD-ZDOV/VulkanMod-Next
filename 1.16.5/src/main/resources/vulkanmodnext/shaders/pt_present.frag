#version 450

layout(location = 0) in vec2 vUv;

layout(set = 0, binding = 0) uniform sampler2D ptFinalColor;
layout(set = 0, binding = 1) uniform sampler2D ptDepth;

layout(location = 0) out vec4 outColor;

void main() {
    vec4 center = texture(ptFinalColor, vUv);
    // Lightweight Contrast Adaptive Sharpening (CAS) when PT Render Scale < 100%
    vec2 texel = 1.0 / vec2(textureSize(ptFinalColor, 0));
    vec2 dUv = max(abs(dFdx(vUv)), abs(dFdy(vUv)));
    if (dUv.x < texel.x * 0.96 || dUv.y < texel.y * 0.96) {
        vec3 n = texture(ptFinalColor, vUv + vec2(0.0, -texel.y)).rgb;
        vec3 s = texture(ptFinalColor, vUv + vec2(0.0,  texel.y)).rgb;
        vec3 w = texture(ptFinalColor, vUv + vec2(-texel.x, 0.0)).rgb;
        vec3 e = texture(ptFinalColor, vUv + vec2( texel.x, 0.0)).rgb;
        vec3 mn = min(center.rgb, min(min(n, s), min(w, e)));
        vec3 mx = max(center.rgb, max(max(n, s), max(w, e)));
        vec3 amp = clamp(min(mn, 1.0 - mx) / max(mx, vec3(1e-4)), 0.0, 1.0);
        float weight = -0.16 * sqrt(max(amp.r, max(amp.g, amp.b)));
        vec3 sharp = (center.rgb + (n + s + w + e) * weight) / (1.0 + 4.0 * weight);
        center.rgb = clamp(sharp, mn, mx);
    }
    outColor = center;
    gl_FragDepth = texture(ptDepth, vUv).r;
}
