#pragma once

static const char* kQuadVertexShader = R"(#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;

uniform mat4 uMvp;
out vec2 vUv;

void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
    vUv = aUv;
}
)";

// AmblyoBye-faithful Dichoptic Gradient Noise Blob Mask Shader for Browser Video Screen
static const char* kDichopticFragmentShader = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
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
uniform vec2 uBrowserTexSize;   // Source browser VirtualDisplay resolution (e.g. 3840x2160)

// Unity ShaderGraph-equivalent 2D Gradient Noise
vec2 gradDir(vec2 p) {
    p = mod(p, 289.0);
    float x = mod((34.0 * p.x + 1.0) * p.x, 289.0) + p.y;
    x = mod((34.0 * x + 1.0) * x, 289.0);
    x = fract(x / 41.0) * 2.0 - 1.0;
    return normalize(vec2(x - floor(x + 0.5), abs(x) - 0.5));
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

// Adaptive 4-tap Rotated Grid Supersampling (RGSS) to keep 2K/4K text sharp without shimmering
vec3 sampleBrowserFiltered(vec2 uv) {
    vec2 dx = dFdx(uv);
    vec2 dy = dFdy(uv);
    vec2 footprint = (abs(dx) + abs(dy)) * uBrowserTexSize;
    float maxScale = max(footprint.x, footprint.y);
    if (maxScale <= 1.25) {
        return texture(uTex, uv).rgb;
    }
    vec2 uv1 = clamp(uv + dx *  0.125 + dy *  0.375, vec2(0.0), vec2(1.0));
    vec2 uv2 = clamp(uv + dx * -0.375 + dy *  0.125, vec2(0.0), vec2(1.0));
    vec2 uv3 = clamp(uv + dx * -0.125 + dy * -0.375, vec2(0.0), vec2(1.0));
    vec2 uv4 = clamp(uv + dx *  0.375 + dy * -0.125, vec2(0.0), vec2(1.0));
    return 0.25 * (
        texture(uTex, uv1).rgb +
        texture(uTex, uv2).rgb +
        texture(uTex, uv3).rgb +
        texture(uTex, uv4).rgb
    );
}

void main() {
    // Android SurfaceTexture origin is top-left; quad vUv.y=1 is top
    vec2 sampleUv = vec2(vUv.x, 1.0 - vUv.y);
    vec3 videoColor = sampleBrowserFiltered(sampleUv);

    if (uTherapyEnabled > 0.5) {
        // Aspect-corrected UVs (16:9) so blobs are circular rather than stretched
        vec2 noiseUv = vec2(sampleUv.x * 1.7778, sampleUv.y) * uBlobScale + uBlobOffset;
        float n = clamp(gradientNoise(noiseUv), 0.0, 1.0);

        float edge = max(uBlobSoftness, 0.001);
        float maskAlpha = 0.0;

        if (uEyeBias <= 0.005) {
            maskAlpha = (uEyeIndex == 0) ? 0.0 : 1.0;
        } else if (uEyeBias >= 0.995) {
            maskAlpha = (uEyeIndex == 0) ? 1.0 : 0.0;
        } else {
            // Left eye (0) sees regions where n >= uEyeBias (masked where n < uEyeBias)
            // Right eye (1) sees complementary regions where n < uEyeBias (masked where n >= uEyeBias)
            float stepVal = smoothstep(uEyeBias - edge, uEyeBias + edge, n);
            maskAlpha = (uEyeIndex == 0) ? (1.0 - stepVal) : stepVal;
        }

        vec3 blobCol = vec3(uBlobGray);
        videoColor = mix(videoColor, blobCol, maskAlpha);
    }

    // Draw VR laser cursor dot on screen
    if (uCursorUv.x >= 0.0 && uCursorUv.y >= 0.0) {
        vec2 delta = (sampleUv - uCursorUv) * vec2(1.7778, 1.0);
        float dist = length(delta);
        if (dist < 0.012) {
            float ring = smoothstep(0.007, 0.011, dist);
            vec3 dotCol = mix(vec3(0.22, 0.74, 0.97), vec3(1.0), ring);
            videoColor = mix(dotCol, videoColor, smoothstep(0.010, 0.012, dist));
        }
    }

    fragColor = vec4(videoColor, 1.0);
}
)";

// Clean Non-Dichoptic Shader for Control Panel (always readable to both eyes)
static const char* kControlPanelFragmentShader = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uTex;
uniform vec2 uCursorUv;

void main() {
    vec2 sampleUv = vec2(vUv.x, 1.0 - vUv.y);
    vec4 col = texture(uTex, sampleUv);

    if (uCursorUv.x >= 0.0 && uCursorUv.y >= 0.0) {
        vec2 delta = (sampleUv - uCursorUv) * vec2(2.1875, 1.0);
        float dist = length(delta);
        if (dist < 0.016) {
            float ring = smoothstep(0.009, 0.014, dist);
            vec3 dotCol = mix(vec3(0.22, 0.74, 0.97), vec3(1.0), ring);
            col.rgb = mix(dotCol, col.rgb, smoothstep(0.013, 0.016, dist));
            col.a = max(col.a, 0.95);
        }
    }

    fragColor = col;
}
)";

// Simple solid-color shader for laser pointers & cinema environment lines
static const char* kSolidVertexShader = R"(#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uMvp;
void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
}
)";

static const char* kSolidFragmentShader = R"(#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 fragColor;
void main() {
    fragColor = uColor;
}
)";
