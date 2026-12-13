#version 330
#moj_import <lumenfx:material_fog.glsl>

layout(std140) uniform EffectFrame {
    vec4 EffectClock;
    vec4 MaterialParameters;
};

in vec2 effectUV;
in vec2 effectUV1;
in vec4 effectColor;
in vec4 effectParticle;
in vec4 effectCustom;
out vec4 fragColor;

float line(float x, float w) {
    return 1.0 - smoothstep(w * 0.32, w + 0.0018, abs(x));
}

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    float r = length(p);
    if (r > 0.99) discard;
    float a = atan(p.y, p.x + 0.00001);
    float spiral = 0.0;
    float stars = 0.0;
    for (int i = 0; i < 5; ++i) {
        float k = float(i);
        float s = t * (0.22 + 0.052 * k) + 1.256637 * k;
        float w = a + s;
        vec2 q = vec2(cos(w), sin(w)) * r;
        float ds = length(q * vec2(1.0, 2.23)) - 0.665;
        float f = t * 0.84 - 1.9 * k;
        vec2 dx = abs(q - vec2(0.665 * cos(f), 0.2982 * sin(f)));
        float flare = exp(-length(dx) * 52.0) + 0.52 * exp(-min(dx.x, dx.y) * 380.0 - length(dx) * 13.4);
        stars += flare;
        spiral += line(ds, 0.0085) * (0.4 + 0.32 * cos(w - f)) + exp(-abs(ds) * 37.0) * 0.26;
    }
    float outer = line(r - 0.798, 0.006) + 0.6 * line(r - 0.74, 0.004);
    float teeth = smoothstep(0.92, 0.995, cos(a * 96.0 + t * 4.6)) * line(r - 0.771, 0.019);
    float sweep = max(0.0, cos(a * 4.0 - t * 1.35));
    float clock = (outer + teeth) * (0.38 + 0.65 * sweep * sweep);
    float flare = exp(-r * 15.0) + 0.5 * exp(-abs(p.x * p.y) * 950.0 - r * 6.0);
    vec3 c = vec3(0.02, 0.78, 1.12) * spiral + vec3(1.65, 0.85, 0.26) * (clock + 1.44 * stars);
    c += vec3(0.86, 1.04, 1.36) * (1.62 * flare + stars);
    float alpha = min(1.0, dot(c, vec3(1.6)));
    if (alpha < 0.004) discard;
    fragColor = lfx_apply_material_fog(vec4(c * 2.55, alpha * effectColor.a));
}
