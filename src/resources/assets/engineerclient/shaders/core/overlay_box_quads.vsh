#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

// Instanced filled boxes (OverlayGpuBatchManager): binding 0 = unit cube faces (same vertex order as
// PrimitiveRenderer.addChainedFilledBoxVertices), binding 1 = one record per box (min relative to the frame origin, size, color).
// ModelOffset = frame origin - camera. Otherwise minecraft:core/position_color.

layout(location = 0) in vec3 Position;
layout(location = 4) in vec3 InstMin;
layout(location = 5) in vec3 InstSize;
layout(location = 6) in vec4 InstColor;

layout(location = 0) out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(InstMin + Position * InstSize + ModelOffset, 1.0);

    vertexColor = InstColor;
}
