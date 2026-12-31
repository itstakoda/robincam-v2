#version 300 es
layout(location = 0) in vec4 aPosition;
layout(location = 1) in vec2 aTexCoord;

// 1.0 when drawing a still into an FBO: glReadPixels returns the bottom row first.
uniform float uFlipY;

out vec2 vTexCoord;

void main() {
    gl_Position = aPosition;
    vTexCoord = vec2(aTexCoord.x, mix(aTexCoord.y, 1.0 - aTexCoord.y, uFlipY));
}
