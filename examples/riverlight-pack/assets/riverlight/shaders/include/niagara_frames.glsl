uniform sampler2D Sampler0;
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
in vec2 effectUV;
in vec4 effectColor;
in vec4 effectParticle;
out vec4 fragColor;

const float tau = 6.2831853;

mat2 turn(float a) { return mat2(cos(a),sin(a),-sin(a),cos(a)); }

// 64 Niagara frames, linear interpolation inside a tile-safe half texel border.
vec3 sampleFrame(vec2 uv, float index) {
    vec2 cell = vec2(mod(index,8.0), floor(index / 8.0));
    vec2 pixel = clamp(uv,0.0,1.0) * 319.0 + 0.5;
    return textureLod(Sampler0,(cell + pixel / 320.0) / 8.0,0.0).rgb;
}

vec3 play(vec2 p, float phase) {
    float k = 63.0 * clamp(phase,0.0,1.0);
    vec2 uv = p * 0.5 + 0.5;
    return mix(sampleFrame(uv,floor(k)),sampleFrame(uv,ceil(k)),fract(k));
}

void lightField(vec2 p, vec3 rgb) {
    float edge = 1.0 - smoothstep(0.87,0.998,max(abs(p.x),abs(p.y)));
    vec3 c = rgb * edge * effectColor.rgb;
    float a = min(1.0,8.0 * max(max(c.r,c.g),c.b));
    if (a < 0.001) discard;
    fragColor = lfx_apply_material_fog(vec4(c,effectColor.a*a));
}
