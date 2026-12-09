#version 330
#extension GL_ARB_separate_shader_objects : require

// minecraft:core/rendertype_outline (glowing entities' outline pass) with a retained, instanced ModelPart mesh
// (RetainedModelEngine): binding 0 = the part's cubes written once with an identity pose and color -1, binding 1 = one record per
// drawn part. position = pose * local, color = mesh color (white) * instance color = the submit's outline color (bit-exact).

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;

layout(location = 8) in vec4 InstPose0;
layout(location = 9) in vec4 InstPose1;
layout(location = 10) in vec4 InstPose2;
layout(location = 15) in vec4 InstColor;

layout(location = 0) out vec4 vertexColor;
layout(location = 1) out vec2 texCoord0;

void main() {
    vec4 local = vec4(Position, 1.0);
    vec3 pos = vec3(dot(InstPose0, local), dot(InstPose1, local), dot(InstPose2, local));
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

    vertexColor = Color * InstColor;
    texCoord0 = UV0;
}
