#version 450

layout(set = 0, binding = 1) uniform sampler2D lightmap;
layout(set = 0, binding = 3, std140) uniform Frame {
    mat4 mvp;
    vec4 fogColor;   // rgb = colour, a = mode: 0 off, 1 linear, 2 exp, 3 exp2
    vec4 fogParams;  // x = start, y = end, z = density
    vec4 lightInfo;
    vec4 lights[32];
    vec4 frameInfo;
    vec4 heightFog;
    vec4 materialSprites[16];
    vec4 water;
    vec4 screenMirror;
    vec4 sun;
    vec4 sunParams;
    vec4 lightShadow;
    vec4 surface;
    vec4 world;
    vec4 eye;
} frame;

// The one texture this batch draws from, in a set of its own.
//
// Three different textures are wanted across a frame — the particle sheet, the
// block atlas for block-shaped particles, rain and snow — and which one it is
// changes several times within the pass. An array indexed by a push constant
// would be the obvious shape, but dynamic indexing of a sampler array is an
// optional device feature this renderer does not ask for, and a driver without
// it fails at pipeline creation rather than at the line that would need it.
// One prepared set per texture costs a descriptor each and works everywhere.
layout(set = 1, binding = 0) uniform sampler2D sprite;

layout(push_constant) uniform Draw {
    // x = alpha cutoff
    // y = 1 on creature geometry, 0 on particles and weather
    // z = 1 to show the shading term on its own, flat grey
    // w = 1 for the shimmer of enchanted armour
    vec4 params;
    // xyz = which way the sun is, in the same camera-relative axes the
    // positions arrive in. w = how much of the shading to believe, 0 = off.
    vec4 sun;
    // rgb = a colour laid over the skin, a = how much of it. This is the red
    // flash of a creature taking damage and the white one of a creeper about
    // to go off; the game does both by replacing what its second texture unit
    // computes, and there is no second texture unit here to replace.
    vec4 overlay;
} draw;

layout(location = 0) in vec4 vColor;
layout(location = 1) in vec2 vUV;
layout(location = 2) in vec2 vLight;
layout(location = 3) in float vDistance;
layout(location = 4) in vec3 vRelative;

layout(location = 0) out vec4 outColor;
#ifdef CREATURE_PASS
layout(location = 1) out vec4 outScene;
#endif

// The face this creature's own geometry is showing.
//
// Every quad the game builds out of ModelRenderer is a face of a box, so it is
// flat, so the derivative of the camera-relative position across it IS the face
// and not an approximation of it. That is the same reason the terrain shader
// takes block normals this way, and it is worth being explicit that this is not
// the other kind of reconstruction: the full-frame passes rebuild a normal from
// the depth buffer and have to guess where one surface ends and the next
// begins, which halos around anything thin. Here there is nothing to guess,
// because the surface is being drawn at the moment the question is asked.
vec3 faceOf(vec3 rel) {
    vec3 cr = cross(dFdx(rel), dFdy(rel));
    float len2 = dot(cr, cr);
    vec3 n = len2 > 1.0e-12 ? cr * inversesqrt(len2) : vec3(0.0, 1.0, 0.0);
    // Turned to face the eye. Which way round a captured model part is wound
    // is whatever the game happened to build, and half of them come out
    // backwards — a creature lit from inside reads as a hole in it.
    return dot(n, rel - frame.eye.xyz) > 0.0 ? -n : n;
}

// How much of its sky light a face keeps, by which way it is turned.
//
// Half at the far end, not none. Taking it to zero is the physically true
// answer and the wrong one for everything this game looks like: a cow's far
// side would go black in open daylight, which vanilla never does, and which
// reads as a fault rather than as shading. The terrain shader refuses the same
// temptation in the same place and for the same reason.
//
// A quarter and three quarters, not a half and a half. The obvious wrap maps a
// face turned fully away to zero — the very case this is written to avoid —
// and only softens the directions short of it. This maps the whole sphere into
// half the range instead: full on gives one, edge on three quarters, full away
// a half, and nothing anywhere reaches nothing.
float sunFacing(vec3 rel) {
    return dot(faceOf(rel), draw.sun.xyz) * 0.25 + 0.75;
}

// The same fog the terrain uses, and it has to be: a particle and the block
// behind it are a block apart, so a difference in how far each one has faded
// reads as the particle glowing.
float fogFactor(int mode) {
    if (mode == 1) {
        float span = frame.fogParams.y - frame.fogParams.x;
        return abs(span) > 1.0e-5 ? (frame.fogParams.y - vDistance) / span : 0.0;
    }
    if (mode == 2) {
        return exp(-frame.fogParams.z * vDistance);
    }
    float scaled = frame.fogParams.z * vDistance;
    return exp(-scaled * scaled);
}

#ifdef CREATURE_PASS
vec3 pbrNeutralTonemap(vec3 color) {
    const float startCompression = 0.8 - 0.04;
    const float desaturation = 0.15;
    float x = min(color.r, min(color.g, color.b));
    float offset = x < 0.08 ? x - 6.25 * x * x : 0.04;
    color = max(color - offset, vec3(0.0));
    float peak = max(color.r, max(color.g, color.b));
    if (peak < startCompression) {
        return color;
    }
    const float d = 1.0 - startCompression;
    float newPeak = 1.0 - d * d / (peak + d - startCompression);
    color *= newPeak / peak;
    float g = 1.0 - 1.0 / (desaturation * (peak - newPeak) + 1.0);
    return mix(color, vec3(newPeak), g);
}
vec3 evalLightColor(int cid) {
    if (cid == 1) return vec3(1.00, 0.36, 0.08);
    if (cid == 2) return vec3(1.00, 0.80, 0.42);
    if (cid == 3) return vec3(0.54, 0.94, 1.00);
    if (cid == 4) return vec3(0.76, 0.30, 1.00);
    if (cid == 5) return vec3(1.00, 0.18, 0.14);
    if (cid == 6) return vec3(0.24, 0.86, 1.00);
    if (cid == 7) return vec3(0.95, 0.96, 1.00);
    return vec3(1.00, 0.62, 0.26);
}
#endif

void main() {
    // Worked out before the alpha test below, because a derivative taken after
    // part of a quad has been discarded is taken across fragments that are no
    // longer there. The branch itself is a push constant — uniform across the
    // whole draw — so the derivative inside it is well defined, and particles
    // never enter it at all.
    float facing = 1.0;
    if (draw.params.y > 0.5 && draw.sun.w > 0.0) {
        facing = mix(1.0, sunFacing(vRelative), draw.sun.w);
    }
    vec4 texel = texture(sprite, vUV) * vColor;
    // Vanilla's alphaFunc, kept per batch: particles cut at one 255th, weather
    // at a tenth. Without it a particle sheet's empty space is drawn as
    // transparent black over the world, which on a premultiplied target is
    // nothing at all — but it still costs the blend and, on the depth-writing
    // batches, would have claimed the depth.
    if (texel.a <= draw.params.x) {
        discard;
    }
    // After the alpha test, so the silhouette shown is the real one.
    if (draw.params.z > 0.5 && draw.params.y > 0.5) {
        outColor = vec4(vec3(facing) * texel.a, texel.a);
#ifdef CREATURE_PASS
        outScene = vec4(vec3(facing) * texel.a, 0.24);
#endif
        return;
    }
    // Only the sky half of the lightmap moves, and that is the whole reason a
    // creature can be shaded at all without the effect being wrong indoors.
    //
    // Vanilla's lightmap is looked up by two coordinates: how much block light
    // reaches this vertex, and how much sky light. The sun is allowed to touch
    // the sky half and nothing else — so a pig standing in a cave by a torch
    // has a sky coordinate of zero, and zero multiplied by any shading at all
    // is still zero. It comes out exactly as vanilla drew it, by construction
    // rather than by tuning.
    //
    // A directional term applied to the finished colour instead — which is all
    // a pass over the whole frame can reach, because by then the two halves
    // have been mixed into one number — cannot tell those apart. It would dim
    // one side of that torchlit pig according to where the sun is, in a cave,
    // at night. That is why this lives here, in the pass that still knows.
    vec2 light = vec2(vLight.x, vLight.y * facing);
    // Over the skin, under the light — the order the game uses, and it shows.
    //
    // Vanilla lays this on its second texture unit and multiplies by the light
    // map on the third, so a creature hurt in the dark is a dark red rather
    // than a lit one. Laying it on after the light instead would make every
    // hurt mob its own lamp, which is the sort of wrong that looks deliberate.
    vec3 tinted = mix(texel.rgb, draw.overlay.rgb, draw.overlay.a);
    // The glint carries no light of its own and takes none from the world.
    //
    // The game turns lighting off for the whole of it, so a shimmer on a
    // creature standing in a cave is exactly as bright as one in open sun —
    // which is the point of it, and which is why it must not go through the
    // light map here either. It also fades to black rather than to the fog,
    // again the game's own choice: what is being added to the picture cannot
    // fade towards a colour brighter than nothing without lighting the fog up.
    bool glint = draw.params.w > 0.5;
    vec3 shaded = glint ? tinted : tinted * texture(lightmap, light).rgb;
#ifdef CREATURE_PASS
    if (!glint && frame.lightInfo.w > 0.5) {
        // In PT mode, shade creatures in the same linear radiance + PBR-neutral tonemap
        // space as pt_trace.comp / pt_svgf_atrous.comp so mobs in caves, shadows, and at
        // night match dark PT terrain instead of glowing with vanilla's sRGB lightmap floor.
        float bl = clamp((vLight.x * 256.0 - 8.0) / 240.0, 0.0, 1.0);
        float sl = clamp((vLight.y * 256.0 - 8.0) / 240.0, 0.0, 1.0);
        vec3 N = faceOf(vRelative);
        vec3 sunRaw = length(frame.sun.xyz) > 1.0e-4 ? normalize(frame.sun.xyz) : vec3(0.0, 1.0, 0.0);
        float sy = sunRaw.y;
        bool day = sy > -0.05;
        float sunHeight = clamp((sy + 0.05) * 3.5, 0.0, 1.0);
        float skyDay = day ? sunHeight : (max(0.0, -sy) * 0.14);
        vec3 lDir = day ? sunRaw : -sunRaw;
        float ndl = max(dot(N, lDir), 0.0);
        float sunVis = smoothstep(0.72, 0.96, sl);
        float skyVis = sl * sl;
        vec3 sunCol = day ? vec3(2.25, 2.15, 1.98) : vec3(0.34, 0.48, 0.82);
        vec3 skyAmb = day ? mix(vec3(0.04, 0.08, 0.16), vec3(0.28, 0.46, 0.78), sunHeight)
                          : vec3(0.018, 0.032, 0.072);
        vec3 ptRad = vec3(0.007);
        ptRad += sunVis * sunCol * skyDay * (0.35 + 0.65 * ndl);
        ptRad += skyVis * skyAmb * (0.55 + 0.45 * max(N.y, 0.0));

        float dynSum = 0.0;
        bool flashlight = frame.eye.w > 0.5;
        vec3 camFwd = flashlight ? normalize(vec3(frame.mvp[0].w, frame.mvp[1].w, frame.mvp[2].w)) : vec3(0.0);
        int lCount = clamp(int(frame.lightInfo.x + 0.5), 0, 32);
        for (int i = 0; i < lCount; i++) {
            vec4 lp = frame.lights[i];
            vec3 toL = lp.xyz - vRelative;
            float d2 = dot(toL, toL);
            int rawW = int(floor(lp.w));
            float r = max(float(rawW & 31), 1.0);
            if (d2 < r * r) {
                float d = sqrt(max(d2, 0.04));
                float spot = 1.0;
                if (flashlight && fract(lp.w) > 0.20) {
                    spot = smoothstep(0.66, 0.90, dot(-toL / d, camFwd)) * 1.55;
                }
                if (spot > 0.001) {
                    float atten = max(0.0, 1.0 - d / r);
                    float w = atten * atten * (r / 15.0) * 1.45 * spot;
                    float lNdl = max(dot(N, toL / d), 0.20);
                    dynSum += w;
                    ptRad += evalLightColor((rawW >> 5) & 7) * (w * lNdl);
                }
            }
        }
        if (bl > 0.02) {
            float fillScale = mix(1.15, 0.18, clamp(dynSum * 0.45, 0.0, 1.0));
            ptRad += vec3(1.0, 0.58, 0.24) * (pow(bl, 2.35) * fillScale);
        }
        vec3 albedo = min(pow(max(tinted, vec3(0.0)), vec3(2.2)), vec3(0.76));
        vec3 mapped = pbrNeutralTonemap(ptRad * albedo * 0.57);
        shaded = pow(clamp(mapped, 0.0, 1.0), vec3(1.0 / 2.2));
    }
#endif
    int mode = int(frame.fogColor.a + 0.5);
    if (mode != 0) {
        shaded = mix(glint ? vec3(0.0) : frame.fogColor.rgb, shaded,
                clamp(fogFactor(mode), 0.0, 1.0));
    }
    // Premultiplied, like the translucent terrain drawn in the same pass and
    // for the same reason: this target is blended over the game's frame a
    // second time, and only colour carrying its own coverage survives that.
    // Opaque creatures are drawn without blending in vanilla (alpha-tested only),
    // so force alpha=1.0 after alpha-test to prevent semi-transparent mobs.
#ifdef CREATURE_PASS
    float outAlpha = glint ? texel.a : 1.0;
    outColor = vec4(shaded * outAlpha, outAlpha);
    // Mirror opaque creatures into colorImage so water refraction sees submerged
    // entities and post-pass occlusion never reads background grass/leaves alpha.
    outScene = glint ? vec4(shaded * texel.a, 0.0) : vec4(shaded, 0.24);
#else
    outColor = vec4(shaded * texel.a, texel.a);
#endif
}
