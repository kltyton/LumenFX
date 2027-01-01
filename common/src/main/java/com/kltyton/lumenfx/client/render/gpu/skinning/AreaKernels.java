package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.gpu.json.GpuProgramCompiler;
import java.util.List;

/** Two-dispatch area CDF for ParticleSurface's 16,384-triangle limit. */
final class AreaKernels {
    private AreaKernels() {}

    // One group computes a 64-face prefix. A second dispatch scans up to 256
    // page totals in shared memory, without atomics or a CPU synchronization.
    private static final String SCAN = """
            layout(local_size_x = 64) in;
            shared float partial[64];
            float inclusive(float value) {
                uint lane = gl_LocalInvocationID.x;
                partial[lane] = value;
                for (uint span = 1u; span < 64u; span *= 2u) {
                    barrier();
                    // Add the same left-half sum to every element of the right
                    // half, preserving monotonicity through zero-area runs.
                    uint first = lane & ~(span - 1u);
                    float left = (lane & span) != 0u ? partial[first - 1u] : 0.0;
                    barrier();
                    value += left;
                    partial[lane] = value;
                }
                barrier();
                return value;
            }
            """;

    private static final String LOCAL = SCAN + """
            struct Vertex { vec4 position; vec4 normal; };
            layout(LFX_BINDING(0), std430) readonly buffer Surface { Vertex vertices[]; };
            layout(LFX_BINDING(1), std430) readonly buffer Triangles { uint indices[]; };
            layout(LFX_BINDING(2), std430) writeonly buffer Parameters { float dst[]; };
            layout(LFX_BINDING(3), std430) writeonly buffer PageSums { float pages[]; };
            void main() {
                uint i = gl_GlobalInvocationID.x, count = uint(indices.length()) / 3u;
                uint at = uint(dst.length()) - 28u * count + 28u * i;
                float area = 0.0;
                if (i < count) {
                    vec3 corner[3];
                    for (uint j = 0u; j < 3u; ++j) {
                        vec3 p = vertices[indices[3u*i+j]].position.xyz;
                        corner[j] = p;
                        uint k = at + 4u + 8u*j;
                        dst[k] = p.x;
                        dst[k+1u] = p.y;
                        dst[k+2u] = p.z;
                    }
                    vec3 n = abs(cross(corner[1]-corner[0], corner[2]-corner[0]));
                    float s = max(n.x,max(n.y,n.z));
                    if (s > 0.0 && !isinf(s) && !any(isnan(n))) area = min(s * length(n/s), 1e33);
                }
                float localSum = inclusive(area);
                if (i < count) dst[at] = localSum;
                if (gl_LocalInvocationID.x == 63u) pages[gl_WorkGroupID.x] = localSum;
                if (i == 0u) pages[uint(pages.length()) - 1u] = float(count);
            }
            """;

    private static final String NORMALIZE = SCAN + """
            layout(LFX_BINDING(0), std430) readonly buffer PageSums { float pages[]; };
            layout(LFX_BINDING(1), std430) buffer Parameters { float dst[]; };
            shared float beforePage;
            void main() {
                uint i = gl_GlobalInvocationID.x, lane = gl_LocalInvocationID.x;
                uint size = uint(pages.length()) - 1u, count = uint(pages[size]);
                uint batch = (size + 63u) / 64u;
                float sum = 0.0;
                for (uint j=lane*batch; j<min(size,(lane+1u)*batch); ++j) sum += pages[j];
                inclusive(sum);
                uint page = gl_WorkGroupID.x, first = page/batch;
                if (lane == 0u) {
                    float prefix = first == 0u ? 0.0 : partial[first-1u];
                    for (uint j=first*batch; j<page; ++j) prefix += pages[j];
                    beforePage = prefix;
                }
                barrier();
                if (i >= count) return;
                float total = partial[63];
                uint at = uint(dst.length()) - 28u * count + 28u * i;
                float weight = min(partial[first], beforePage + min(dst[at], pages[page]));
                float cdf = total > 0.0 ? weight / total : float(i+1u)/float(count);
                dst[at] = i+1u == count ? 1.0 : clamp(cdf, 0.0, 1.0);
            }
            """;

    record Programs(ShaderProgram local, ShaderProgram normalize) {}
    private static Programs programs;

    static synchronized Programs compile() {
        if (programs == null) programs = new Programs(
                GpuProgramCompiler.compile("lfsk_area_local", LOCAL, SkinKernels.GROUP, List.of(
                        SkinKernels.buffer("Surface", 0, ComputeAccess.READ_ONLY),
                        SkinKernels.buffer("Triangles", 1, ComputeAccess.READ_ONLY),
                        SkinKernels.buffer("Parameters", 2, ComputeAccess.WRITE_ONLY),
                        SkinKernels.buffer("PageSums", 3, ComputeAccess.WRITE_ONLY))),
                GpuProgramCompiler.compile("lfsk_area_normalize", NORMALIZE, SkinKernels.GROUP, List.of(
                        SkinKernels.buffer("PageSums", 0, ComputeAccess.READ_ONLY),
                        SkinKernels.buffer("Parameters", 1, ComputeAccess.READ_WRITE))));
        return programs;
    }
}
