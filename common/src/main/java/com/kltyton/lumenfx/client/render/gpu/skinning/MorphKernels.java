package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.gpu.json.GpuProgramCompiler;
import java.util.List;

/** Optional LFM1/2 stage before the existing LFSK deform and attachment jobs. */
final class MorphKernels {
    private MorphKernels() {}

    // Write only xyz and normal.xyz. The influence start and count in lanes 3 and 7 are opaque uints.
    private static final String BLEND = """
            layout(local_size_x = 64) in;
            layout(LFX_BINDING(0), std430) readonly buffer Planes { float planes[]; };
            layout(LFX_BINDING(1), std430) readonly buffer Weights { float weights[]; };
            layout(LFX_BINDING(2), std430) buffer BindVertices { float vertices[]; };
            void main() {
                uint i = gl_GlobalInvocationID.x;
                uint n = uint(vertices.length()) / 8u;
                if (i >= n) return;
                uint stride = uint(planes.length()) / (n * (1u + uint(weights.length())));
                float v[6];
                for (uint k = 0u; k < 6u; ++k) v[k] = planes[stride * i + k];
                for (uint j = 0u; j < uint(weights.length()); ++j) {
                    float w = weights[j];
                    if (w == 0.0) continue;
                    uint base = stride * ((j + 1u) * n + i);
                    for (uint k = 0u; k < 6u; ++k) v[k] += w * planes[base + k];
                }
                for (uint k = 0u; k < 3u; ++k) {
                    vertices[8u*i + k] = v[k];
                    vertices[8u*i + 4u + k] = v[3u+k];
                }
            }
            """;

    // Disjoint scalar lanes: each invocation reads positions only and owns one normal.
    private static final String NORMALS = """
            layout(local_size_x = 64) in;
            layout(LFX_BINDING(0), std430) readonly buffer Fans { uvec2 fans[]; };
            layout(LFX_BINDING(1), std430) buffer BindVertices { float vertices[]; };
            vec3 point(uint i) {
                uint at = 8u*i;
                return vec3(vertices[at], vertices[at+1u], vertices[at+2u]);
            }
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= uint(vertices.length()) / 8u) return;
                uvec2 range = fans[i];
                if (range.y == 0u) return;
                vec3 p = point(i), normal = vec3(0);
                for (uint j = 0u; j < range.y; ++j) {
                    uvec2 pair = fans[range.x + j];
                    normal += cross(point(pair.x) - p, point(pair.y) - p);
                }
                float size = max(abs(normal.x),max(abs(normal.y),abs(normal.z)));
                normal = size > 0.0 && !isinf(size) ? normalize(normal / size) : vec3(0,1,0);
                for (uint k = 0u; k < 3u; ++k) vertices[8u*i + 4u + k] = normal[k];
            }
            """;

    record Programs(ShaderProgram blend, ShaderProgram normals) {}

    private static Programs programs;

    static synchronized Programs compile() {
        if (programs == null) {
            programs = new Programs(
                    GpuProgramCompiler.compile("lfm1_blend", BLEND, SkinKernels.GROUP,
                            List.of(read("Planes", 0), read("Weights", 1), vertices(2))),
                    GpuProgramCompiler.compile("lfm1_normals", NORMALS, SkinKernels.GROUP,
                            List.of(read("Fans", 0), vertices(1))));
        }
        return programs;
    }

    private static ShaderBinding read(String name, int index) {
        return new ShaderBinding.StorageBuffer(name, ComputeAccess.READ_ONLY, 0, index, index);
    }

    private static ShaderBinding vertices(int index) {
        return new ShaderBinding.StorageBuffer("BindVertices", ComputeAccess.READ_WRITE, 0, index, index);
    }
}
