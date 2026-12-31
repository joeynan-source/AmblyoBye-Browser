#pragma once

inline constexpr const char* kQuadVertexShader = R"(#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;

uniform mat4 uMvp;
uniform mat4 uTexMatrix;
out vec2 vUv;
out vec2 vTexUv;

void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
    vUv = aUv;
    vTexUv = (uTexMatrix * vec4(aUv, 0.0, 1.0)).xy;
}
)";

// AmblyoBye-faithful Dichoptic Gradient Noise Blob Mask Shader for Browser Video Screen
// Enhanced with 4-tap RGSS supersampling, Contrast-Adaptive Sharpening (CAS), and true sRGB-to-Linear output
inline constexpr const char* kDichopticFragmentShader = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
in vec2 vTexUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform int uEyeIndex;          // 0 = Left Eye, 1 = Right Eye
uniform float uTherapyEnabled;  // 1.0 = ON, 0.0 = OFF
uniform float uEyeBias;         // 0.0 .. 1.0 (AmblyoBye _BlobClipping)
uniform float uBlobScale;       // Noise frequency (AmblyoBye _BlobScale)
uniform float uBlobGray;        // 0.0 .. 1.0 grayscale color (AmblyoBye _BlobColor)
uniform vec2 uBlobOffset;       // Random offset shifted every BlobTimer seconds
uniform float uBlobSoftness;    // Edge feathering (0.0 .. 0.15)
uniform vec2 uCursorUv;         // (-1, -1) if no cursor; (0..1, 0..1) Android top-left UV
uniform float uOutputSrgb;      // 1.0 if swapchain is GL_SRGB8_ALPHA8, 0.0 if linear/RGBA8
uniform float uSharpenStrength; // 0.0 .. 1.0 CAS sharpening strength

vec3 srgbToLinear(vec3 c) {
    vec3 low = c / 12.92;
    vec3 high = pow((max(c, vec3(0.0)) + 0.055) / 1.055, vec3(2.4));
    return mix(low, high, step(vec3(0.04045), c));
}

// 4-tap Rotated Grid Super-Sampling (RGSS) + bounded CAS sharpening for 4K external textures
// NOTE: samples uTex directly (external samplers as function params break some Adreno drivers)
vec3 sampleEnhanced(vec2 uv, float sharpen) {
    vec2 dx = clamp(dFdx(uv), vec2(-0.004), vec2(0.004));
    vec2 dy = clamp(dFdy(uv), vec2(-0.004), vec2(0.004));

    vec2 o1 =  0.375 * dx + 0.125 * dy;
    vec2 o2 = -0.125 * dx + 0.375 * dy;

    vec3 c0 = texture(uTex, uv).rgb;
    vec3 c1 = texture(uTex, uv + o1).rgb;
    vec3 c2 = texture(uTex, uv - o1).rgb;
    vec3 c3 = texture(uTex, uv + o2).rgb;
    vec3 c4 = texture(uTex, uv - o2).rgb;

    vec3 aa = 0.25 * (c1 + c2 + c3 + c4);
    vec3 mn = min(c0, min(min(c1, c2), min(c3, c4)));
    vec3 mx = max(c0, max(max(c1, c2), max(c3, c4)));
    vec3 amp = sqrt(clamp(min(mn, 1.0 - mx) / max(mx, vec3(1e-4)), 0.0, 1.0));
    vec3 sharp = aa + (c0 - aa) * (sharpen * 0.55 * amp);
    return mix(aa, clamp(sharp, mn, mx), step(0.001, sharpen));
}

// Unity ShaderGraph-equivalent 2D Gradient Noise
vec2 gradDir(vec2 p) {
    p = mod(p, 289.0);
    float x = mod((34.0 * p.x + 1.0) * p.x, 289.0) + p.y;
    x = mod((34.0 * x + 1.0) * x, 289.0);
    x = fract(x / 41.0) * 2.0 - 1.0;
    vec2 g = vec2(x - floor(x + 0.5), abs(x) - 0.5);
    float gLen = length(g);
    return (gLen > 1e-5) ? (g / gLen) : vec2(1.0, 0.0);
}

float gradientNoise(vec2 p) {
    vec2 ip = floor(p);
    vec2 fp = fract(p);
    float d00 = dot(gradDir(ip), fp);
    float d01 = dot(gradDir(ip + vec2(0.0, 1.0)), fp - vec2(0.0, 1.0));
    float d10 = dot(gradDir(ip + vec2(1.0, 0.0)), fp - vec2(1.0, 0.0));
    float d11 = dot(gradDir(ip + vec2(1.0, 1.0)), fp - vec2(1.0, 1.0));
    fp = fp * fp * fp * (fp * (fp * 6.0 - 15.0) + 10.0);
    return mix(mix(d00, d01, fp.y), mix(d10, d11, fp.y), fp.x) + 0.5;
}

void main() {
    // Android top-left logical UV for cursor & dichoptic noise mask
    vec2 uiUv = vec2(vUv.x, 1.0 - vUv.y);
    vec3 videoColor = sampleEnhanced(vTexUv, clamp(uSharpenStrength, 0.0, 1.0));

    if (uTherapyEnabled > 0.5) {
        float eyeBias = clamp(uEyeBias, 0.0, 1.0);
        float blobScale = max(uBlobScale, 0.1);
        float blobGray = clamp(uBlobGray, 0.0, 1.0);
        float edge = clamp(uBlobSoftness, 0.001, 0.5);

        // Aspect-corrected UVs (16:9) so blobs are circular rather than stretched
        vec2 noiseUv = vec2(uiUv.x * 1.7777778, uiUv.y) * blobScale + uBlobOffset;
        float n = clamp(gradientNoise(noiseUv), 0.0, 1.0);

        float maskAlpha = 0.0;
        if (eyeBias <= 0.005) {
            maskAlpha = (uEyeIndex == 0) ? 0.0 : 1.0;
        } else if (eyeBias >= 0.995) {
            maskAlpha = (uEyeIndex == 0) ? 1.0 : 0.0;
        } else {
            // Left eye (0) sees regions where n >= eyeBias (masked where n < eyeBias)
            // Right eye (1) sees complementary regions where n < eyeBias (masked where n >= eyeBias)
            float stepVal = smoothstep(eyeBias - edge, eyeBias + edge, n);
            maskAlpha = (uEyeIndex == 0) ? (1.0 - stepVal) : stepVal;
        }

        videoColor = mix(videoColor, vec3(blobGray), clamp(maskAlpha, 0.0, 1.0));
    }

    // Draw VR laser cursor dot on screen
    if (uCursorUv.x >= 0.0 && uCursorUv.x <= 1.0 && uCursorUv.y >= 0.0 && uCursorUv.y <= 1.0) {
        vec2 delta = (uiUv - uCursorUv) * vec2(1.7777778, 1.0);
        float dist = length(delta);
        if (dist < 0.012) {
            float ring = smoothstep(0.007, 0.011, dist);
            vec3 dotCol = mix(vec3(0.22, 0.74, 0.97), vec3(1.0), ring);
            videoColor = mix(dotCol, videoColor, smoothstep(0.010, 0.012, dist));
        }
    }

    if (uOutputSrgb > 0.5) {
        videoColor = srgbToLinear(videoColor);
    }

    // Analytical 1.5px edge anti-aliasing to eliminate quad border shimmering/jitter in VR
    vec2 edgeDist = min(vUv, 1.0 - vUv);
    vec2 edgeFw = max(fwidth(vUv), vec2(1e-4));
    vec2 edgeFade = smoothstep(vec2(0.0), edgeFw * 1.5, edgeDist);
    float edgeAlpha = edgeFade.x * edgeFade.y;

    fragColor = vec4(videoColor, edgeAlpha);
}
)";

// Clean Non-Dichoptic Shader for Control Panel (always readable to both eyes)
inline constexpr const char* kControlPanelFragmentShader = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
in vec2 vTexUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform vec2 uCursorUv;
uniform float uOutputSrgb;

vec3 srgbToLinear(vec3 c) {
    vec3 low = c / 12.92;
    vec3 high = pow((max(c, vec3(0.0)) + 0.055) / 1.055, vec3(2.4));
    return mix(low, high, step(vec3(0.04045), c));
}

void main() {
    vec2 uiUv = vec2(vUv.x, 1.0 - vUv.y);
    vec2 dx = clamp(dFdx(vTexUv), vec2(-0.003), vec2(0.003));
    vec2 dy = clamp(dFdy(vTexUv), vec2(-0.003), vec2(0.003));
    vec2 o1 =  0.375 * dx + 0.125 * dy;
    vec2 o2 = -0.125 * dx + 0.375 * dy;

    vec4 col = 0.25 * (
        texture(uTex, vTexUv + o1) +
        texture(uTex, vTexUv - o1) +
        texture(uTex, vTexUv + o2) +
        texture(uTex, vTexUv - o2)
    );

    if (uCursorUv.x >= 0.0 && uCursorUv.x <= 1.0 && uCursorUv.y >= 0.0 && uCursorUv.y <= 1.0) {
        vec2 delta = (uiUv - uCursorUv) * vec2(2.1875, 1.0);
        float dist = length(delta);
        if (dist < 0.016) {
            float ring = smoothstep(0.009, 0.014, dist);
            vec3 dotCol = mix(vec3(0.22, 0.74, 0.97), vec3(1.0), ring);
            col.rgb = mix(dotCol, col.rgb, smoothstep(0.013, 0.016, dist));
            col.a = max(col.a, 0.95);
        }
    }

    if (uOutputSrgb > 0.5) {
        col.rgb = srgbToLinear(col.rgb);
    }

    // Analytical 1.5px edge anti-aliasing for crisp, jitter-free panel borders
    vec2 edgeDist = min(vUv, 1.0 - vUv);
    vec2 edgeFw = max(fwidth(vUv), vec2(1e-4));
    vec2 edgeFade = smoothstep(vec2(0.0), edgeFw * 1.5, edgeDist);
    col.a *= edgeFade.x * edgeFade.y;

    fragColor = col;
}
)";

// Simple solid-color shader for laser pointers & cinema environment lines
inline constexpr const char* kSolidVertexShader = R"(#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
uniform mat4 uMvp;
void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
}
)";

inline constexpr const char* kSolidFragmentShader = R"(#version 300 es
precision highp float;
uniform vec4 uColor;
out vec4 fragColor;
void main() {
    fragColor = uColor;
}
)";
