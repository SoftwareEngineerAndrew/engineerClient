#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

// Retained world overlay quads (OverlayGpuBatchManager). = minecraft:core/position_color with Position relative to the
// layer's integer origin and ModelOffset = origin - camera added before the camera rotation.

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;

layout(location = 0) out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position + ModelOffset, 1.0);

    vertexColor = Color;
}
