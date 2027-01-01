#version 330
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
in vec4 effectColor;
in vec2 effectUV;
out vec4 fragColor;

void main() {
    vec2 uv = effectUV * 2.0 - 1.0;
    float r2 = dot(uv, uv);
    if (r2 >= 1.0) discard;
    if (MaterialParameters.x == 1.0) {
        vec3 n = vec3(uv, sqrt(1.0 - r2));
        float spec = pow(max(0.0, dot(n, normalize(vec3(-0.4, -0.5, 0.8)))), 21.0);
        float rim = smoothstep(0.48, 0.96, r2);
        vec3 tint = mix(effectColor.rgb, vec3(1.0), spec + 0.27 * rim);
        float cover = (0.38 + rim * 0.49 + spec * 0.45) * (1.0 - smoothstep(0.82, 1.0, r2));
        fragColor = vec4(tint * MaterialParameters.w, effectColor.a * cover);
        return;
    }
    float phase = EffectClock.x * MaterialParameters.z;
    float folds = sin(uv.x * 9.0 + phase + sin(uv.y * 5.0)) * cos(uv.y * 7.0 - phase);
    float body = 1.0 - smoothstep(0.03, 1.0, r2 + MaterialParameters.y * folds * r2);
    vec3 tint = effectColor.rgb;
    if (MaterialParameters.x == 2.0) {
        tint = mix(tint, vec3(1.0), exp2(-r2 * 12.0) * 0.54);
        body *= body;
    } else {
        body *= 0.84 + 0.16 * folds;
    }
    fragColor = vec4(tint * MaterialParameters.w, effectColor.a * body * (1.0 - r2));
}
