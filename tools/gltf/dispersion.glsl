#if LFX_SCENE_COLOR
layout(std140) uniform EffectView {
    vec4 CameraRight;
    vec4 CameraUp;
    vec4 Geometry;
};
#moj_import <lumenfx:srgb.glsl>
#moj_import <lumenfx:material_view.glsl>
#moj_import <lumenfx:material_scene_color.glsl>

// Project the refracted exit direction into local framebuffer pixels. Derivatives
// use the rasterized mesh itself, including the current projection and viewport.
vec3 studioRay(vec3 direction, vec3 normal, float index, float path, vec3 dx, vec3 dy) {
    vec3 ray = refract(direction, normal, 1.0/index);
    vec3 exitPoint = effectPosition + ray*path;
    vec3 delta = safeUnit(exitPoint, direction)-direction;
    float xx = dot(dx,dx), yy = dot(dy,dy), xy = dot(dx,dy);
    float det = xx*yy-xy*xy;
    vec2 pixels = vec2(0.0);
    if (det > 1e-24)
        pixels = mat2(yy,-xy,-xy,xx)*vec2(dot(dx,delta),dot(dy,delta))/det;
    vec2 texel = vec2(Geometry.w,CameraUp.w);
    vec2 offset = clamp(pixels*texel,vec2(-0.2),vec2(0.2));
    vec2 uv = clamp(lfx_scene_color_default_uv()+offset,texel*0.5,1.0-texel*0.5);
    return lfx_material_scene_color(uv).rgb;
}

vec3 studioGlass(vec3 v, vec3 normal, vec3 indices, float path) {
    vec3 incoming = -v;
    vec3 face = dot(v,normal) < 0.0 ? -normal : normal;
    vec3 dx = dFdx(incoming), dy = dFdy(incoming);
#if LFX_GLTF_DISPERSION
    vec3 scene = vec3(studioRay(incoming,face,indices.r,path,dx,dy).r,
                      studioRay(incoming,face,indices.g,path,dx,dy).g,
                      studioRay(incoming,face,indices.b,path,dx,dy).b);
#else
    vec3 scene = studioRay(incoming,face,indices.g,path,dx,dy);
#endif
#if LFX_PARTICLE_GAMMA_TARGET
    scene = linearToSrgb(scene);
#endif
    return scene;
}
#endif
