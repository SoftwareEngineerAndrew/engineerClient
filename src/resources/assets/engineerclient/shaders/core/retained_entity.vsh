#version 330
#extension GL_ARB_separate_shader_objects : require

// minecraft:core/entity with a retained, instanced ModelPart mesh (io.github.aeterna.gpu.RetainedPipelines / RetainedModelEngine):
// binding 0 = one model part's cubes written once by the active Cube.compile (vanilla or Sodium's writer) with an identity pose,
//             light 0, no overlay and color -1 (white);
// binding 1 = one record per drawn part instance. Every per-vertex value compile derives from the draw is rebuilt here:
//   position = pose * local (fog uses it, as vanilla's camera-relative Position)
//   normal   = normal matrix * local direction, normalized when the pose's normals are untrusted (InstNormal0.w), then quantized
//              like BufferBuilder.normalIntValue / Sodium NormI8 (trunc(clamp(n) * 127)) + SNORM8 read (/ 127)
//   color    = mesh color (white) * instance color = the submit's tinted color, bit-exact (1.0 * x = x)
//   light    = instance light, overlay = instance overlay (the mesh's UV1 / UV2 are unused)
// Defines mirror core/entity exactly (PER_FACE_LIGHTING, NO_CARDINAL_LIGHTING, EMISSIVE, NO_OVERLAY, APPLY_TEXTURE_MATRIX, GLINT,
// OIT_ALPHA_ONLY); outputs keep vanilla's locations so the fragment shader is vanilla's.

#if defined(PER_FACE_LIGHTING) || !defined(NO_CARDINAL_LIGHTING)
#include <minecraft:light.glsl>
#endif
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 5) in vec3 Normal;

layout(location = 8) in vec4 InstPose0;
layout(location = 9) in vec4 InstPose1;
layout(location = 10) in vec4 InstPose2;
layout(location = 11) in vec4 InstNormal0;
layout(location = 12) in vec4 InstNormal1;
layout(location = 13) in vec4 InstNormal2;
layout(location = 14) in ivec4 InstLightOverlay;
layout(location = 15) in vec4 InstColor;

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler1;
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler2;
#endif

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;

#ifdef PER_FACE_LIGHTING
layout(location = 2) out vec4 vertexPerFaceColorBack;
layout(location = 3) out vec4 vertexPerFaceColorFront;
#else
layout(location = 2) out vec4 vertexColor;
#endif

#ifndef EMISSIVE
layout(location = 4) out vec4 lightMapColor;
#endif

#ifndef NO_OVERLAY
layout(location = 5) out vec4 overlayColor;
#endif

layout(location = 6) out vec2 texCoord0;
#ifdef GLINT
layout(location = 7) out vec2 texCoordGlint;
#endif

void main() {
    vec4 local = vec4(Position, 1.0);
    vec3 pos = vec3(dot(InstPose0, local), dot(InstPose1, local), dot(InstPose2, local));
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);

    vec3 n = vec3(dot(InstNormal0.xyz, Normal), dot(InstNormal1.xyz, Normal), dot(InstNormal2.xyz, Normal));
    if (InstNormal0.w != 0.0) {
        n = normalize(n);
    }
    n = trunc(clamp(n, -1.0, 1.0) * 127.0) / 127.0;
    vec4 color = Color * InstColor;

#ifdef PER_FACE_LIGHTING
    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, n);
    vertexPerFaceColorBack = minecraft_mix_light_separate(-light, color);
    vertexPerFaceColorFront = minecraft_mix_light_separate(light, color);
#elif defined(NO_CARDINAL_LIGHTING)
    vertexColor = color;
#else
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, n, color);
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
    lightMapColor = sample_lightmap(Sampler2, InstLightOverlay.xy);
#endif

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
    overlayColor = texelFetch(Sampler1, InstLightOverlay.zw, 0);
#endif

    texCoord0 = UV0;

#ifdef APPLY_TEXTURE_MATRIX
    texCoord0 = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
#endif

#ifdef GLINT
    texCoordGlint = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
#endif
}
