#version 330
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
in vec4 effectColor;
in vec2 effectUV;
out vec4 fragColor;

void main() {
    float edge = abs(effectUV.y - MaterialParameters.x);
    float hot = exp2(-edge * MaterialParameters.y);
    float halo = max(0.0, 1.0 - edge * 1.95);
    float amount = hot + MaterialParameters.z * halo * halo;
    vec3 light = mix(effectColor.rgb, vec3(1.0), hot * 0.74);
    fragColor = vec4(light * MaterialParameters.w, effectColor.a * amount);
}
