#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

// Retained world overlay lines (OverlayGpuBatchManager). = minecraft:core/rendertype_lines with:
//  - Position relative to the layer's integer origin; ModelOffset = origin - camera, added first, so everything after
//    (screen-space width, fog distances) sees the same camera-relative position the old CPU path baked in.
//  - LineWidth < 0: camera-anchored tracer. Position = target; the vertices with Normal.x > 0 are the start, which is
//    TextureMat[3].xyz (camera-relative look point, old drawTracer: camera + directionFromRotation). Direction = what the old
//    path packed: (end - start) clamped per component to [-1, 1] (trusted-normal pose, no normalize) and stored as SNORM8.

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec3 Normal;
layout(location = 3) in float LineWidth;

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
    vec3 pos = Position + ModelOffset;
    vec3 dir = Normal;
    float width = LineWidth;
    if (LineWidth < 0.0) {
        vec3 start = TextureMat[3].xyz;
        dir = trunc(clamp(pos - start, -1.0, 1.0) * 127.0) / 127.0;
        if (Normal.x > 0.0) {
            pos = start;
        }
        width = -LineWidth;
    }

    vec4 linePosStart = ProjMat * VIEW_SCALE * ModelViewMat * vec4(pos, 1.0);
    vec4 linePosEnd = ProjMat * VIEW_SCALE * ModelViewMat * vec4(pos + dir, 1.0);

    vec3 ndc1 = linePosStart.xyz / linePosStart.w;
    vec3 ndc2 = linePosEnd.xyz / linePosEnd.w;

    vec2 lineScreenDirection = normalize((ndc2.xy - ndc1.xy) * ScreenSize);
    vec2 lineOffset = vec2(-lineScreenDirection.y, lineScreenDirection.x) * width / ScreenSize;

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
    vertexColor = Color;
}
