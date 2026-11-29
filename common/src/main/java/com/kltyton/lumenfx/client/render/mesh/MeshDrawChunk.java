package com.kltyton.lumenfx.client.render.mesh;

import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry.Section;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;

/** A material section with GPU geometry ready for the Niagara mesh vertex factory. */
public interface MeshDrawChunk {
    Section section();
    int indexCount();
    LumenGpuBuffer vertices();
    LumenGpuBuffer indices();
    LumenGpuBuffer info();
}
