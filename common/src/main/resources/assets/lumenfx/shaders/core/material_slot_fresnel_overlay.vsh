#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:sample_lightmap.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform sampler2D Sampler2;

out vec3 vViewPos;
out vec3 vViewNormal;
out vec2 vTexCoord0;
out vec4 vVertexColor;
out vec4 vLightMapColor;

void main() {
    vec4 viewPos4 = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * viewPos4;
    vViewPos = viewPos4.xyz;

    mat3 mv3 = mat3(ModelViewMat);
    float det = determinant(mv3);
    mat3 normalMat = abs(det) > 1e-8 ? transpose(inverse(mv3)) : mv3;
    float nLen = length(Normal);
    vec3 unitN = nLen > 1e-5 ? (Normal / nLen) : vec3(0.0, 0.0, 1.0);
    vec3 viewN = normalMat * unitN;
    float vnLen = length(viewN);
    vViewNormal = vnLen > 1e-5 ? (viewN / vnLen) : vec3(0.0, 0.0, 1.0);

    vTexCoord0 = UV0;
    vVertexColor = Color;
    vLightMapColor = sample_lightmap(Sampler2, UV2);
}
