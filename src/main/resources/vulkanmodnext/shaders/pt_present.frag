#version 450

layout(set = 0, binding = 0) uniform sampler2D ptFinalColor;
layout(set = 0, binding = 1) uniform sampler2D ptDepth;

layout(location = 0) out vec4 outColor;

void main() {
    ivec2 px = ivec2(gl_FragCoord.xy);
    outColor = texelFetch(ptFinalColor, px, 0);
    gl_FragDepth = texelFetch(ptDepth, px, 0).r;
}
