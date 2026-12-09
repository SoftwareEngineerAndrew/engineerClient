#version 330
#extension GL_ARB_separate_shader_objects : require

// minecraft:core/item with a retained, instanced mesh (io.github.aeterna.gpu.RetainedPipelines / RetainedItemEngine):
// binding 0 = the item's quads written once by VertexConsumer.putBakedQuad with an identity pose, light 0 and no overlay;
// binding 1 = one record per drawn item. Every per-vertex value vanilla's putBakedQuad derives from the draw is rebuilt here:
//   position = pose * local (fog uses it, as vanilla's camera-relative Position)
//   normal   = normal matrix * local direction, normalized when the pose's normals are untrusted (InstNormal0.w), then
//              quantized like BufferBuilder.normalIntValue (trunc(clamp(n) * 127)) + SNORM8 read (/ 127)
//   light    = LightCoordsUtil.lightCoordsWithEmission(instance light, quad emission): the mesh's UV2 holds the emission
//              packed both ways (written with light 0), zero for non-emissive quads
//   overlay  = instance overlay

#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 4) in ivec2 UV2;
layout(location = 6) in vec3 Normal;

layout(location = 8) in vec4 InstPose0;
layout(location = 9) in vec4 InstPose1;
layout(location = 10) in vec4 InstPose2;
layout(location = 11) in vec4 InstNormal0;
layout(location = 12) in vec4 InstNormal1;
layout(location = 13) in vec4 InstNormal2;
layout(location = 14) in ivec4 InstLightOverlay;

#ifndef OIT_ALPHA_ONLY
uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
#endif
layout(location = 2) out vec4 vertexColor;
#ifndef OIT_ALPHA_ONLY
layout(location = 3) out vec4 lightMapColor;
layout(location = 4) out vec4 overlayColor;
#endif

layout(location = 5) out vec2 texCoord0;
#ifdef GLINT
layout(location = 6) out vec2 texCoordGlint;
#endif

ivec2 retained_light(ivec2 light, ivec2 emission) {
    if (emission.x == 0 && emission.y == 0) {
        return light;
    }
    return max((light >> 4) & 15, emission >> 4) << 4;
}

void main() {
    vec4 local = vec4(Position, 1.0);
    vec3 pos = vec3(dot(InstPose0, local), dot(InstPose1, local), dot(InstPose2, local));
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

    vec3 n = vec3(dot(InstNormal0.xyz, Normal), dot(InstNormal1.xyz, Normal), dot(InstNormal2.xyz, Normal));
    if (InstNormal0.w != 0.0) {
        n = normalize(n);
    }
    n = trunc(clamp(n, -1.0, 1.0) * 127.0) / 127.0;

    #ifndef OIT_ALPHA_ONLY
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    #endif
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, n, Color);
    #ifndef OIT_ALPHA_ONLY
    lightMapColor = sample_lightmap(Sampler2, retained_light(InstLightOverlay.xy, UV2));
    overlayColor = texelFetch(Sampler1, InstLightOverlay.zw, 0);
    #endif

    texCoord0 = UV0;
    #ifdef GLINT
    texCoordGlint = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
    #endif
}
