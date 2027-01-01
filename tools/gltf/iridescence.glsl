// Airy reflectance at three representative wavelengths. Approximate finite
// channel bandwidth by attenuating the phase cross term at large path delay.
vec3 airyLayer(float outer, vec3 inner, vec3 phase) {
    vec3 product = outer*inner;
    vec3 interference = 2.0*product*phase;
    return (outer*outer + inner*inner + interference)
           / max(vec3(1e-7), 1.0 + product*product + interference);
}

vec3 filmReflectance(vec3 baseF0, float cosine, float index, float nm) {
    // Infer a real substrate index in each band, including for colored metals.
    vec3 amplitude = min(sqrt(clamp(baseF0,0.0,1.0)), vec3(0.99999));
    vec3 substrate = (1.0+amplitude)/(1.0-amplitude);
    float sine2 = max(0.0,1.0-cosine*cosine);
    float filmCos = sqrt(max(0.0, 1.0 - sine2/(index*index)));
    vec3 baseCos = sqrt(max(vec3(0.0), 1.0 - sine2/(substrate*substrate)));
    float outerS = (cosine-index*filmCos)/max(1e-7,cosine+index*filmCos);
    float outerP = (index*cosine-filmCos)/max(1e-7,index*cosine+filmCos);
    vec3 innerS = (index*filmCos - substrate*baseCos)/max(vec3(1e-7),index*filmCos + substrate*baseCos);
    vec3 innerP = (substrate*filmCos - index*baseCos)/max(vec3(1e-7),substrate*filmCos + index*baseCos);
    const vec3 wavelengths = vec3(610.0, 545.0, 455.0);
    vec3 angle = (4.0*PI*index*nm*filmCos)/wavelengths;
    vec3 spread = angle*vec3(30.0,28.0,23.0)/wavelengths;
    vec3 phase = cos(min(angle,vec3(256.0))) * exp(-0.5*spread*spread);
    return clamp(0.5*(airyLayer(outerS,innerS,phase)+airyLayer(outerP,innerP,phase)),0.0,1.0);
}
