# SPDX-License-Identifier: GPL-3.0-or-later
"""Mesh-only preview material. The generated shader may be reused under MIT."""
SHADER = """#version 330
// SPDX-License-Identifier: MIT
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
uniform sampler2D Sampler0;
uniform sampler2D LfxChannels;
uniform sampler2D LfxNormal;
uniform sampler2D LfxEmission;
in vec2 effectUV;
in vec4 effectColor;
in vec3 effectPosition;
in vec3 effectNormal;
in vec4 effectTangent;
out vec4 fragColor;

vec3 direction(vec3 v, vec3 fallback) {
    return dot(v, v) > 1e-10 ? normalize(v) : fallback;
}
void main() {
    vec4 base = texture(Sampler0, effectUV);
    vec4 rmct = texture(LfxChannels, effectUV);
    vec3 bump = texture(LfxNormal, effectUV).rgb * 2.0 - 1.0;
    vec3 lightOut = texture(LfxEmission, effectUV).rgb * MaterialParameters.y;
    vec3 n = direction(effectNormal, vec3(0, 0, 1));
    vec3 t = effectTangent.xyz - n * dot(effectTangent.xyz, n);
    t = direction(t, abs(n.z) > .95 ? vec3(1,0,0) : normalize(cross(vec3(0,0,1), n)));
    vec3 b = cross(n, t) * sign(effectTangent.w);
    n = direction(mat3(t, b, n) * bump, n).xzy;
    if (!gl_FrontFacing) n = -n;
    vec3 eye = direction(-effectPosition, vec3(0,0,1));
    vec3 key = normalize(vec3(-.45, .80, .38));
    vec3 h = direction(eye + key, n);
    float nl = max(dot(n, key), 0.0);
    float nv = clamp(dot(n, eye), 0.0, 1.0);
    float nh = clamp(dot(n, h), 0.0, 1.0);
    float fresnel = pow(1.0 - nv, 5.0);
    vec3 pigment = pow(max(base.rgb, vec3(0)), vec3(2.2));
    vec3 f0 = mix(vec3(.04), pigment, rmct.g);
    float gloss = mix(220.0, 3.0, sqrt(rmct.r));
    vec3 specular = mix(f0, vec3(1), fresnel) * pow(nh, gloss) * (.5 + gloss * .045);
    float varnish = rmct.b * (.04 + .96 * fresnel) * pow(nh, 140.0) * 6.0;
    vec3 diffuse = pigment * (.26 + .85 * nl) * (1.0 - .82 * rmct.g);
    vec3 shaded = diffuse + (specular + vec3(varnish)) * nl + lightOut;
    float opacity = base.a * (1.0 - rmct.a * (1.0 - fresnel) * .85);
    fragColor = vec4(pow(max(shaded, vec3(0)), vec3(1.0 / 2.2)), opacity) * effectColor;
}
"""
