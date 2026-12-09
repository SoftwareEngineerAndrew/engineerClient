#version 330
#extension GL_ARB_separate_shader_objects : require

// minecraft:core/text with a retained, instanced mesh (io.github.aeterna.gpu.RetainedPipelines / RetainedTextEngine):
// binding 0 = glyph quads built once with an identity pose (text-local units), binding 1 = one record per drawn name tag.
// Position = the instance pose applied to the local vertex = exactly what vanilla's GlyphRenderer bakes on the CPU (so fog uses
// the same camera-relative position); the light comes from the instance (vanilla bakes one light for every glyph of a submit).

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
#include <minecraft:fog.glsl>
#include <minecraft:sample_lightmap.glsl>
#endif

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;

layout(location = 8) in vec4 InstPose0;
layout(location = 9) in vec4 InstPose1;
layout(location = 10) in vec4 InstPose2;
#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
layout(location = 14) in ivec4 InstLightOverlay;
#endif

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
uniform sampler2D Sampler2;
layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
#endif

layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec2 texCoord0;

void main() {
    vec4 local = vec4(Position, 1.0);
    vec3 pos = vec3(dot(InstPose0, local), dot(InstPose1, local), dot(InstPose2, local));
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    vertexColor = Color * sample_lightmap(Sampler2, InstLightOverlay.xy);
#else
    vertexColor = Color;
#endif
    texCoord0 = UV0;
}
