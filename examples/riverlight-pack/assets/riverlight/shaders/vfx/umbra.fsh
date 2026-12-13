#version 330
in vec2 effectUV;
in vec4 effectColor;
out vec4 fragColor;

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    // Extinction only, no positive RGB to bloom under night exposure.
    float r = length(p);
    float a = (1.0 - smoothstep(0.29, 0.98, r)) * effectColor.a;
    if (a < 0.001) discard;
    fragColor = vec4(0.0, 0.0, 0.0, a);
}
