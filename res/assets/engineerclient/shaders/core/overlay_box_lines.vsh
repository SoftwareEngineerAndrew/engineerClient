#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

// Instanced box outlines (OverlayGpuBatchManager): binding 0 = unit cube edges (same vertex order as
// PrimitiveRenderer.renderLineBox, Normal = edge direction), binding 1 = one record per box: min relative to the frame origin
// (camera block), size, color, width. ModelOffset = frame origin - camera. Otherwise minecraft:core/rendertype_lines.
// Edge direction = what the old path packed: the edge's length along its axis clamped to 1 (trusted-normal pose), as SNORM8.

layout(location = 0) in vec3 Position;
layout(location = 2) in vec3 Normal;
layout(location = 4) in vec3 InstMin;
layout(location = 5) in vec3 InstSize;
layout(location = 6) in vec4 InstColor;
layout(location = 7) in float InstWidth;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;

const float VIEW_SHRINK = 1.0 - (1.0 / 256.0);
const mat4 VIEW_SCALE = mat4(
    VIEW_SHRINK, 0.0, 0.0, 0.0,
    0.0, VIEW_SHRINK, 0.0, 0.0,
    0.0, 0.0, VIEW_SHRINK, 0.0,
    0.0, 0.0, 0.0, 1.0
);

void main() {
    vec3 pos = InstMin + Position * InstSize + ModelOffset;

    vec4 linePosStart = ProjMat * VIEW_SCALE * ModelViewMat * vec4(pos, 1.0);
    vec3 dir = Normal * (trunc(min(abs(InstSize), vec3(1.0)) * 127.0) / 127.0);
    vec4 linePosEnd = ProjMat * VIEW_SCALE * ModelViewMat * vec4(pos + dir, 1.0);

    vec3 ndc1 = linePosStart.xyz / linePosStart.w;
    vec3 ndc2 = linePosEnd.xyz / linePosEnd.w;

    vec2 lineScreenDirection = normalize((ndc2.xy - ndc1.xy) * ScreenSize);
    vec2 lineOffset = vec2(-lineScreenDirection.y, lineScreenDirection.x) * InstWidth / ScreenSize;

    if (lineOffset.x < 0.0) {
        lineOffset *= -1.0;
    }

    if (gl_VertexIndex % 2 == 0) {
        gl_Position = vec4((ndc1 + vec3(lineOffset, 0.0)) * linePosStart.w, linePosStart.w);
    } else {
        gl_Position = vec4((ndc1 - vec3(lineOffset, 0.0)) * linePosStart.w, linePosStart.w);
    }

    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    vertexColor = InstColor;
}
