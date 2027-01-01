#version 330 core
in vec4 PositionBody;
in vec4 NormalMaterial;
in vec4 UvInterior;
out vec3 normal;
out vec3 uvCut;
out vec2 material;
out vec3 localPosition;
void main() {
    vec3 world = PositionBody.xyz - vec3(0.0, 2.1, 0.0);
    vec3 view = vec3(dot(world, vec3(.94, 0., -.342)),
                     dot(world, vec3(-.086, .968, -.235)),
                     dot(world, vec3(.332, .25, .91)));
    gl_Position = vec4(view.x / 4.25, view.y / 2.65, -view.z / 14.0, 1.0);
    normal = NormalMaterial.xyz;
    uvCut = UvInterior.xyz;
    material = vec2(NormalMaterial.w, PositionBody.w);
    localPosition = PositionBody.xyz;
}
