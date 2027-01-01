#version 330 core
in vec3 normal;
in vec3 uvCut;
in vec2 material;
in vec3 localPosition;
out vec4 fragColor;
void main() {
    vec3 N = normalize(normal);
    vec3 L = normalize(vec3(-.32, .8, .65));
    vec3 V = normalize(vec3(.332, .25, .91));
    float edge = pow(1.0 - max(0.0, dot(N,V)), 3.0);
    float shine = pow(max(0.0, dot(N, normalize(L+V))), 27.0);
    float band = .015 * sin(uvCut.y*70.0 + sin(uvCut.x*6.0));
    vec3 enamel = mix(vec3(.04,.21,.34),vec3(.12,.74,.78),clamp(localPosition.y/4.5,0.0,1.0));
    vec3 interior = mix(vec3(1.,.46,.13),vec3(1.,.82,.51),fract(.69 * material.x + .383 * material.y));
    vec3 base = mix(enamel, interior, uvCut.z) + band;
    fragColor = vec4(base * (.48 + .52*max(0.0,dot(N,L))) + edge * vec3(.45,.7,.72) + shine*.65,1.);
}
