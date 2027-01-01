#version 330
// Generated from validated scalars and texture slots. Mesh shader only.
in vec3 effectNormal;
in vec4 effectTangent;
in vec3 effectPosition;
in vec4 effectVertexColor;
in vec4 effectMeshUV01;
in vec4 effectMeshUV23;
in vec4 effectMeshUV45;
in vec4 effectMeshUV67;
#if LFX_APPLY_FOG && !LFX_PIXEL_FOG
in vec4 effectFog;
#endif
out vec4 fragColor;
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
/*SAMPLERS*/
const float PI = 3.14159265;
float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 safeUnit(vec3 v, vec3 fallback) { return dot(v,v) > 1e-10 ? normalize(v) : fallback; }
vec3 decodeColor(vec3 rgb) {
    return mix(rgb/12.92, pow((rgb + 0.055)/1.055, vec3(2.4)), step(vec3(0.04045),rgb));
}
vec3 lighting(vec3 N, vec3 V, vec3 L, vec3 H, float roughness, vec3 f0, out vec3 f) {
    float nl = sat(dot(N,L)), nv = max(0.0001,sat(dot(N,V))), nh = sat(dot(N,H));
    float a = max(0.035, roughness*roughness);
    float a2 = a*a;
    float den = nh*nh*(a2-1.0)+1.0;
    float D = a2/(PI*den*den);
    float lambdaV = nl*sqrt(nv*nv*(1.0-a2)+a2);
    float lambdaL = nv*sqrt(nl*nl*(1.0-a2)+a2);
    f = f0+(1.0-f0)*pow(1.0-sat(dot(V,H)),5.0);
    return nl*D*f*(0.5/max(0.00001,lambdaV+lambdaL));
}
vec3 surfaceNormal(vec3 n, vec3 map, vec2 uv) {
    vec3 x = dFdx(effectPosition), y = dFdy(effectPosition);
    vec2 s = dFdx(uv), t = dFdy(uv);
    float det = s.x*t.y - s.y*t.x;
    vec3 tangent = safeUnit((x*t.y-y*s.y)*sign(det), effectTangent.xzy);
    tangent = safeUnit(tangent-n*dot(n,tangent), effectTangent.xzy);
    vec3 b = cross(n,tangent);
    float hand = abs(det)>1e-10 ? sign(dot(b,(y*s.x-x*t.x)*sign(det))) : -effectTangent.w;
    return safeUnit(mat3(tangent,b*hand,n)*map,n);
}
void main() {
    vec3 N = safeUnit(effectNormal.xzy, vec3(0.0,1.0,0.0)) * (gl_FrontFacing ? 1.0 : -1.0);
    vec3 V = safeUnit(-effectPosition, N);
    vec4 base = effectVertexColor;
    vec3 radiance = vec3(0.0);
    /*EVALUATE*/
    fragColor = vec4(radiance * MaterialParameters.y, base.a);
    /*AFTER_EXPOSURE*/
    #if LFX_APPLY_FOG && !LFX_PIXEL_FOG
    #if LFX_FOG_BLEND == 1
    fragColor.rgb *= effectFog.a;
    #elif LFX_FOG_BLEND == 2
    fragColor.rgb = fragColor.rgb * effectFog.a + effectFog.rgb * fragColor.a;
    #else
    fragColor.rgb = fragColor.rgb * effectFog.a + effectFog.rgb;
    #endif
    #endif
}
