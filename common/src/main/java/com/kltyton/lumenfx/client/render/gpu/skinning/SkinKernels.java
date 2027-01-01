package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.gpu.json.GpuProgramCompiler;
import java.util.ArrayList;
import java.util.List;

final class SkinKernels {
    static final int GROUP = 64;
    private static final String PALETTE = """
            layout(local_size_x = 64) in;
            layout(LFX_BINDING(0), std430) readonly buffer Worlds { mat4 worlds[]; };
            layout(LFX_BINDING(1), std430) readonly buffer InverseBinds { mat4 inverseBinds[]; };
            layout(LFX_BINDING(2), std430) writeonly buffer Palette { mat4 palette[]; };
            #ifdef LFX_PLACEMENT
            layout(LFX_BINDING(3), std430) readonly buffer Placement { mat4 localInstance; };
            #endif
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= uint(worlds.length())) return;
                mat4 joint = worlds[i] * inverseBinds[i];
                #ifdef LFX_PLACEMENT
                joint = joint * localInstance;
                #endif
                palette[i] = joint;
            }
            """;
    private static final String DEFORM = """
            layout(local_size_x = 64) in;
            struct BindVertex { vec3 position; uint first; vec3 normal; uint count; };
            struct Influence { uint joint; float weight; };
            struct Vertex { vec4 position; vec4 normal; };
            layout(LFX_BINDING(0), std430) readonly buffer BindVertices { BindVertex inputs[]; };
            layout(LFX_BINDING(1), std430) readonly buffer Influences { Influence influences[]; };
            layout(LFX_BINDING(2), std430) readonly buffer Palette { mat4 palette[]; };
            layout(LFX_BINDING(3), std430) writeonly buffer Surface { Vertex outputs[]; };
            #ifdef LFX_BATCH
            layout(LFX_BINDING(LFX_BATCH), std430) readonly buffer Placements { mat4 copies[]; };
            #endif
            #ifdef LFX_TANGENTS
            layout(LFX_BINDING(4), std430) readonly buffer Planes { float planes[]; };
            layout(LFX_BINDING(5), std430) readonly buffer Weights { float weights[]; };
            layout(LFX_BINDING(6), std430) writeonly buffer Tangents { vec4 tangents[]; };
            vec3 readTangent(uint v) {
                uint at = 10u * v + 6u;
                return vec3(planes[at], planes[at + 1u], planes[at + 2u]);
            }
            #endif
            void main() {
                uint dst = gl_GlobalInvocationID.x;
                if (dst >= uint(outputs.length())) return;
                #ifdef LFX_BATCH
                uint i = dst % uint(inputs.length());
                #else
                uint i = dst;
                #endif
                BindVertex v = inputs[i];
                mat4 m = mat4(0.0);
                for (uint j = 0u; j < v.count; ++j) {
                    Influence w = influences[v.first + j];
                    m += w.weight * palette[w.joint];
                }
                #ifdef LFX_BATCH
                m = m * copies[dst / uint(inputs.length())];
                #endif
                vec3 p = (m * vec4(v.position, 1.0)).xyz;
                // Normal direction of inverse-transpose, including reflected and non-uniform scales.
                vec3 x = m[0].xyz, y = m[1].xyz, z = m[2].xyz;
                float scale = max(max(length(x), length(y)), length(z));
                if (scale > 0.0) { x /= scale; y /= scale; z /= scale; }
                mat3 cof = mat3(cross(y,z), cross(z,x), cross(x,y));
                vec3 n = cof * v.normal;
                if (dot(x, cof[0]) < 0.0) n = -n;
                float n2 = dot(n,n);
                n = n2 > 1e-20 && !isinf(n2) ? n * inversesqrt(n2) : vec3(0,1,0);
                if (any(isinf(p)) || any(isnan(p))) p = v.position;
                outputs[dst].position = vec4(p,1.0);
                outputs[dst].normal = vec4(n,0.0);
                #ifdef LFX_TANGENTS
                vec3 t = readTangent(i);
                for (uint k = 0u; k < uint(weights.length()); ++k) {
                    if (weights[k] != 0.0)
                        t += weights[k] * readTangent((k + 1u) * uint(inputs.length()) + i);
                }
                t = mat3(x,y,z) * t;
                t -= n * dot(n,t);
                float t2 = dot(t,t);
                vec3 axis = abs(n.y) > 0.9 ? vec3(1,0,0) : vec3(0,1,0);
                t = t2 > 1e-20 && !isinf(t2) ? t * inversesqrt(t2) : normalize(cross(axis,n));
                float handedness = planes[10u * i + 9u] * (dot(x,cof[0]) < 0.0 ? -1.0 : 1.0);
                tangents[dst] = vec4(t, handedness);
                #endif
            }
            """;

    // Expand once during upload. Preserve corner order for anchor and UV correspondence.
    private static final String BATCH_INDICES = """
            layout(local_size_x = 64) in;
            struct BindVertex { vec3 position; uint first; vec3 normal; uint count; };
            layout(LFX_BINDING(0), std430) readonly buffer BindVertices { BindVertex base[]; };
            layout(LFX_BINDING(1), std430) readonly buffer Triangles { uint indices[]; };
            layout(LFX_BINDING(2), std430) writeonly buffer Expanded { uint result[]; };
            void main() {
                uint dst = gl_GlobalInvocationID.x;
                if (dst >= uint(result.length())) return;
                uint count = uint(indices.length());
                uint src = indices[dst % count];
                // Keep the source binding live on GL drivers that optimize a length-only block away.
                if (src >= uint(base.length()) || base[src].count == 0u) return;
                result[dst] = src + (dst / count) * uint(base.length());
            }
            """;

    private static final String ATTACH = """
            layout(local_size_x = 64) in;
            struct Vertex { vec4 position; vec4 normal; };
            struct Anchor { uint triangle; float a; float b; float c; };
            layout(LFX_BINDING(0), std430) readonly buffer Surface { Vertex vertices[]; };
            layout(LFX_BINDING(1), std430) readonly buffer Triangles { uint indices[]; };
            layout(LFX_BINDING(2), std430) readonly buffer Anchors { Anchor anchors[]; };
            layout(LFX_BINDING(3), std430) writeonly buffer Points { Vertex points[]; };
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= uint(anchors.length())) return;
                Anchor k = anchors[i];
                uint first = 3u * k.triangle;
                Vertex a = vertices[indices[first]];
                Vertex b = vertices[indices[first + 1u]];
                Vertex c = vertices[indices[first + 2u]];
                vec3 n = a.normal.xyz * k.a + b.normal.xyz * k.b + c.normal.xyz * k.c;
                points[i].position = a.position * k.a + b.position * k.b + c.position * k.c;
                points[i].normal = dot(n,n) > 1e-20 ? vec4(normalize(n),0) : a.normal;
            }
            """;

    // Bind a zero-based prefix ending immediately after this surface's triangle records.
    // This permits arbitrary packed offsets without changing SSBO alignment or allocating UBOs.
    private static final String PARTICLE_POSITIONS = """
            layout(local_size_x = 64) in;
            struct Vertex { vec4 position; vec4 normal; };
            layout(LFX_BINDING(0), std430) readonly buffer Surface { Vertex vertices[]; };
            layout(LFX_BINDING(1), std430) readonly buffer Triangles { uint indices[]; };
            layout(LFX_BINDING(2), std430) writeonly buffer Parameters { float dst[]; };
            void main() {
                uint i = gl_GlobalInvocationID.x;
                uint count = uint(indices.length());
                if (i >= count) return;
                uint base = uint(dst.length()) - (count / 3u) * 28u;
                uint k = base + (i / 3u) * 28u + 4u + (i % 3u) * 8u;
                vec3 p = vertices[indices[i]].position.xyz;
                dst[k] = p.x;
                dst[k + 1u] = p.y;
                dst[k + 2u] = p.z;
            }
            """;

    private static final String SWEPT_NODES = """
            layout(local_size_x = 64) in;
            struct Vertex { vec4 position; vec4 normal; };
            layout(LFX_BINDING(0), std430) readonly buffer OldPose { Vertex prev[]; };
            layout(LFX_BINDING(1), std430) readonly buffer NewPose { Vertex nextPose[]; };
            layout(LFX_BINDING(2), std430) readonly buffer Triangles { uint indices[]; };
            layout(LFX_BINDING(3), std430) writeonly buffer Nodes { vec4 nodes[]; };
            shared vec3 lower[64], upper[64];
            void main() {
                uint i=gl_GlobalInvocationID.x, k=gl_LocalInvocationID.x, page=gl_WorkGroupID.x;
                uint faces=uint(indices.length())/3u;
                uint base=uint(nodes.length())-8u*faces-2u*((faces+63u)/64u);
                uint block=base+page*(64u*8u+2u);
                vec3 lo=vec3(1e30), hi=-lo;
                if (i<faces) {
                    uint dst=block+2u+8u*k;
                    for (uint j=0u; j<3u; ++j) {
                        uint v=indices[3u*i+j];
                        vec3 p=prev[v].position.xyz, q=nextPose[v].position.xyz;
                        lo=min(lo,min(p,q)); hi=max(hi,max(p,q));
                        nodes[dst+2u+j]=vec4(p,0);
                        nodes[dst+5u+j]=vec4(q-p,0);
                    }
                    nodes[dst]=vec4(lo,8); nodes[dst+1u]=vec4(hi,1);
                }
                lower[k]=lo; upper[k]=hi;
                for (uint stride=32u;stride>0u;stride>>=1u) {
                    barrier();
                    if (k<stride) {
                        lower[k]=min(lower[k],lower[k+stride]);
                        upper[k]=max(upper[k],upper[k+stride]);
                    }
                }
                if (k==0u) {
                    uint size=2u+8u*min(64u,faces-64u*page);
                    nodes[block]=vec4(lower[0],float(size));
                    nodes[block+1u]=vec4(upper[0],0);
                }
            }
            """;

    record Programs(ShaderProgram palette, ShaderProgram deform, ShaderProgram attach, ShaderProgram positions,
                    ShaderProgram swept) {}

    private static volatile Programs programs;
    private static ShaderProgram placed;
    private static ShaderProgram tangent;
    private static ShaderProgram batch;
    private static ShaderProgram tangentBatch;
    private static ShaderProgram batchIndices;

    static synchronized ShaderProgram placed() {
        if (placed == null) placed = GpuProgramCompiler.compile("lfsk_v1_placed",
                "#define LFX_PLACEMENT\n" + PALETTE, GROUP, List.of(
                        buffer("Worlds", 0, ComputeAccess.READ_ONLY),
                        buffer("InverseBinds", 1, ComputeAccess.READ_ONLY),
                        buffer("Palette", 2, ComputeAccess.WRITE_ONLY),
                        buffer("Placement", 3, ComputeAccess.READ_ONLY)));
        return placed;
    }

    static synchronized ShaderProgram tangent() {
        if (tangent == null) tangent = deformation(true, false);
        return tangent;
    }

    static synchronized ShaderProgram batch(boolean tangents) {
        if (tangents) {
            if (tangentBatch == null) tangentBatch = deformation(true, true);
            return tangentBatch;
        }
        if (batch == null) batch = deformation(false, true);
        return batch;
    }

    static synchronized ShaderProgram batchIndices() {
        if (batchIndices == null) batchIndices = program("batch_indices", BATCH_INDICES,
                "BindVertices", "Triangles", "Expanded");
        return batchIndices;
    }

    private static ShaderProgram deformation(boolean tangents, boolean merged) {
        var bindings = new ArrayList<ShaderBinding>();
        bindings.add(buffer("BindVertices", 0, ComputeAccess.READ_ONLY));
        bindings.add(buffer("Influences", 1, ComputeAccess.READ_ONLY));
        bindings.add(buffer("Palette", 2, ComputeAccess.READ_ONLY));
        bindings.add(buffer("Surface", 3, ComputeAccess.WRITE_ONLY));
        String defines = "";
        if (tangents) {
            defines = "#define LFX_TANGENTS\n";
            bindings.add(buffer("Planes", 4, ComputeAccess.READ_ONLY));
            bindings.add(buffer("Weights", 5, ComputeAccess.READ_ONLY));
            bindings.add(buffer("Tangents", 6, ComputeAccess.WRITE_ONLY));
        }
        if (merged) {
            defines += "#define LFX_BATCH " + bindings.size() + "\n";
            bindings.add(buffer("Placements", bindings.size(), ComputeAccess.READ_ONLY));
        }
        String name = (tangents ? "lfm2_deform" : "lfsk_v1_deform") + (merged ? "_batch" : "");
        return GpuProgramCompiler.compile(name, defines + DEFORM, GROUP, bindings);
    }

    static ShaderBinding buffer(String name, int index, ComputeAccess access) {
        return new ShaderBinding.StorageBuffer(name, access, 0, index, index);
    }

    static Programs compile() {
        Programs result = programs;
        if (result != null) return result;
        synchronized (SkinKernels.class) {
            if (programs == null) {
                programs = new Programs(program("palette", PALETTE, "Worlds", "InverseBinds", "Palette"),
                        program("deform", DEFORM, "BindVertices", "Influences", "Palette", "Surface"),
                        program("attach", ATTACH, "Surface", "Triangles", "Anchors", "Points"),
                        program("particle_positions", PARTICLE_POSITIONS, "Surface", "Triangles", "Parameters"),
                        program("swept_nodes", SWEPT_NODES, "OldPose", "NewPose", "Triangles", "Nodes"));
            }
            return programs;
        }
    }

    private static ShaderProgram program(String name, String source, String... buffers) {
        var bindings = new ArrayList<ShaderBinding>();
        for (int i = 0; i < buffers.length; i++) {
            var access = i == buffers.length - 1 ? ComputeAccess.WRITE_ONLY : ComputeAccess.READ_ONLY;
            bindings.add(new ShaderBinding.StorageBuffer(buffers[i], access, 0, i, i));
        }
        return GpuProgramCompiler.compile("lfsk_v1_" + name, source, GROUP, bindings);
    }

    private SkinKernels() {}
}
