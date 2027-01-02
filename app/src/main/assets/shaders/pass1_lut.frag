#version 300 es
precision highp float;
precision highp sampler3D;

in vec2 vTexCoord;
out vec4 FragColor;

uniform sampler2D uInputTexture;
uniform sampler3D uLut3D;
uniform vec2 uTexelSize;          // vec2(1.0 / width, 1.0 / height)
uniform float uLutIntensity;      // 0.0 to 1.0
uniform float uClarityStrength;   // 0.0 for original looks, 0.25-0.40 color, 0.45-0.60 BW HC
uniform float uGrainStrength;     // 0.0-0.02 subtle, 0.045-0.065 BW HC
uniform float uVignetteAmount;    // 0.0 to 0.65 radial edge falloff
uniform float uTimeSeed;          // Frame seed for non-static grain
uniform float uIsMonochrome;      // 1.0 for B&W looks to ensure neutral grain/channels
uniform float uFineGrain;      // 1.0 for per-pixel grain, 0.0 for the softer original grain

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec4 rawColor = texture(uInputTexture, vTexCoord);
    vec3 clampedRGB = clamp(rawColor.rgb, 0.0, 1.0);
    float lutSize = float(textureSize(uLut3D, 0).x);

    // Every look's curve is defined on display-encoded values, so sample the LUT with them directly
    vec3 lutCoord = clampedRGB * ((lutSize - 1.0) / lutSize) + 0.5 / lutSize;
    vec3 mappedRGB = texture(uLut3D, lutCoord).rgb;
    vec3 graded = mix(rawColor.rgb, mappedRGB, uLutIntensity);

    // Optional neutral luminance guard for B&W looks
    if (uIsMonochrome > 0.5) {
        float monoLuma = dot(graded, vec3(0.2126, 0.7152, 0.0722));
        graded = mix(graded, vec3(monoLuma), uLutIntensity * 0.25);
    }

    float luma = dot(graded, vec3(0.299, 0.587, 0.114));
    float midtoneMask = clamp(4.0 * luma * (1.0 - luma), 0.0, 1.0);

    vec3 detailed = graded;

    // 2. Midtone micro-contrast (clarity) without sky/black halos
    if (uClarityStrength > 0.001) {
        vec3 blur = (
            texture(uInputTexture, vTexCoord + vec2( uTexelSize.x,  0.0)).rgb +
            texture(uInputTexture, vTexCoord + vec2(-uTexelSize.x,  0.0)).rgb +
            texture(uInputTexture, vTexCoord + vec2( 0.0,  uTexelSize.y)).rgb +
            texture(uInputTexture, vTexCoord + vec2( 0.0, -uTexelSize.y)).rgb
        ) * 0.25;
        vec3 highPass = rawColor.rgb - blur;
        detailed = clamp(detailed + highPass * uClarityStrength * midtoneMask, 0.0, 1.0);
    }

    // 3. Luminance-scaled film grain
    if (uGrainStrength > 0.001) {
        if (uFineGrain > 0.5) {
            float noise = (hash12(gl_FragCoord.xy + uTimeSeed) - 0.5) * 2.0;
            detailed = clamp(detailed + noise * uGrainStrength * midtoneMask, 0.0, 1.0);
        } else {
            float n = hash12(vTexCoord * 1024.0 + vec2(uTimeSeed * 17.3, uTimeSeed * 31.7)) - 0.5;
            float origLuma = dot(detailed, vec3(0.2126, 0.7152, 0.0722));
            float origMidtoneWeight = 1.0 - abs(origLuma - 0.45) * 1.4;
            detailed += n * uGrainStrength * clamp(origMidtoneWeight, 0.25, 1.0);
        }
    }

    // 4. Radial edge vignette (optical falloff)
    if (uVignetteAmount > 0.001) {
        vec2 centered = vTexCoord - vec2(0.5);
        float dist = length(centered * vec2(1.0, 0.85));
        float vig = smoothstep(0.35, 0.92, dist);
        detailed *= (1.0 - vig * uVignetteAmount);
    }

    FragColor = vec4(clamp(detailed, 0.0, 1.0), rawColor.a);
}
