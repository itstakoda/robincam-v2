#version 300 es
precision highp float;

in vec2 vTexCoord;
out vec4 FragColor;

uniform sampler2D uColorTexture;      // Output from Pass 1 (3D LUT + clarity + grain)
uniform sampler2D uDepthTexture;      // Non-blocking LiteRT depth/subject mask (0.0=near, 1.0=far)
uniform vec2 uResolution;             // Output resolution in pixels
uniform float uFocusDepth;            // Normalized depth at tap/center target
uniform float uApertureNormalized;    // 0.0 (f/1.2) to 1.0 (f/5.6+)
uniform float uMaxBlurRadius;         // e.g., 16.0 - 22.0 px
uniform float uCatEyeVignette;        // 0.0 to 0.55 radial mechanical vignetting strength
uniform float uApertureModeEnabled;   // 1.0 = active, 0.0 = bypass straight to Pass 1 output
uniform float uBlurScale;             // 1.0 at 1440 px long side, so blur looks the same at any size
uniform int uDepthTurns;              // Quarter turns (clockwise) from the depth map to this image

// uDepthTexture is in sensor orientation; the JPEG pixels may be rotated.
vec2 toDepthUV(vec2 uv) {
    if (uDepthTurns == 1) return vec2(uv.y, 1.0 - uv.x);
    if (uDepthTurns == 2) return 1.0 - uv;
    if (uDepthTurns == 3) return vec2(1.0 - uv.y, uv.x);
    return uv;
}

float computeLuminance(vec3 color) {
    return dot(color, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec4 centerColor = texture(uColorTexture, vTexCoord);

    if (uApertureModeEnabled < 0.5) {
        FragColor = centerColor;
        return;
    }

    float currentDepth = texture(uDepthTexture, toDepthUV(vTexCoord)).r;

    // 1. Focal plane deadzone keeps the entire subject sharp
    float focalThickness = mix(0.05, 0.25, uApertureNormalized);
    float rawDiff = abs(currentDepth - uFocusDepth);
    float coc = smoothstep(focalThickness, focalThickness + 0.35, rawDiff);

    // Stop down blur intensity cleanly at higher f-stops
    float blurRadius = coc * uMaxBlurRadius * mix(1.0, 0.15, uApertureNormalized);

    // Subtle radial cat-eye mechanical vignetting (stronger wide open)
    vec2 centered = vTexCoord - vec2(0.5);
    float r = length(centered * vec2(1.0, 0.85));
    float openFactor = mix(1.0, 0.15, uApertureNormalized);
    float catEye = 1.0 - smoothstep(0.32, 0.90, r) * (uCatEyeVignette * openFactor);

    if (blurRadius < 0.75) {
        FragColor = vec4(centerColor.rgb * catEye, centerColor.a);
        return;
    }

    // 2. Depth-aware 16-sample gather kernel (prevents foreground bleeding / white halos)
    float scaledRadius = blurRadius * uBlurScale;
    float lod = max(0.0, log2(scaledRadius / 6.0));
    vec4 accumColor = textureLod(uColorTexture, vTexCoord, lod);
    float accumWeight = 1.0;
    const int sampleCount = 16;

    for (int i = 0; i < sampleCount; i++) {
        float angle = float(i) * (6.2831853 / float(sampleCount));
        vec2 offset = (vec2(cos(angle), sin(angle)) * scaledRadius) / uResolution;
        vec2 sampleUV = clamp(vTexCoord + offset, 0.0, 1.0);

        float sampleDepth = texture(uDepthTexture, toDepthUV(sampleUV)).r;
        vec4 sampledColor = textureLod(uColorTexture, sampleUV, lod);

        // Depth-aware rejection prevents foreground bleeding / white halos
        float depthWeight = smoothstep(currentDepth - 0.12, currentDepth + 0.05, sampleDepth);
        float highlightWeight = 1.0 + max(0.0, computeLuminance(sampledColor.rgb) - 0.75) * 2.5;
        float w = depthWeight * highlightWeight;

        accumColor += sampledColor * w;
        accumWeight += w;
    }

    vec3 bokehRGB = (accumColor / accumWeight).rgb * catEye;
    FragColor = vec4(clamp(bokehRGB, 0.0, 1.0), centerColor.a);
}
