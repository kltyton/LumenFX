// Compute the basis in the same space as effectPosition. Swapping Y/Z reverses handedness.
mat3 meshFrame(vec3 n) {
    vec3 t = effectTangent.xzy;
    vec3 ref = abs(n.y) < 0.95 ? vec3(0.,1.,0.) : vec3(1.,0.,0.);
    t = safeUnit(t - dot(n,t)*n, normalize(cross(ref,n)));
    return mat3(t, cross(n,t)*(effectTangent.w > 0. ? -1. : 1.), n);
}

mat3 uvFrame(vec3 n, vec2 uv) {
    vec3 x = dFdx(effectPosition), y = dFdy(effectPosition);
    vec2 s = dFdx(uv), t = dFdy(uv);
    float det = s.x*t.y - s.y*t.x;
    if (abs(det) < 1e-10) return meshFrame(n);
    vec3 du = (x*t.y-y*s.y)*sign(det);
    vec3 dv = (y*s.x-x*t.x)*sign(det);
    du -= dot(n,du)*n;
    if (dot(du,du) < 1e-10) return meshFrame(n);
    vec3 u = normalize(du), v = cross(n,u);
    return mat3(u, dot(v,dv) < 0. ? -v : v, n);
}

// Use the ordinary Studio lobe for zero strength and singular projected directions.
vec3 oriented(vec3 n, vec3 v, vec3 l, vec3 h, float roughness, vec3 f0,
              out vec3 f, vec3 grain, float amount) {
    vec3 along = grain - dot(grain,n)*n;
    if (amount <= 0.0 || dot(along,along) < 1e-10)
        return lighting(n,v,l,h,roughness,f0,f);
    along = normalize(along);
    mat3 toLocal = transpose(mat3(along, cross(n,along), n));
    float a = max(0.035,roughness*roughness);
    vec3 axes = vec3(mix(a,1.,amount*amount),a,1.);
    vec3 q = (toLocal*h)/axes;
    float norm2 = max(dot(q,q),1e-6);
    float density = 1.0/(PI*axes.x*axes.y*norm2*norm2);
    float nl = sat(dot(n,l)), nv = max(0.0001,sat(dot(n,v)));
    float masking = nl*length(axes*(toLocal*v)) + nv*length(axes*(toLocal*l));
    f = f0 + (1.0-f0)*pow(1.0-sat(dot(v,h)),5.0);
    return f*(0.5*nl*density/max(masking,0.00001));
}
