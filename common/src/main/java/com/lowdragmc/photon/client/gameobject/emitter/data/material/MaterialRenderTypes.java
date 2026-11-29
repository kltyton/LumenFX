/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.gameobject.emitter.data.material;

import com.lowdragmc.photon.Photon;
import com.lowdragmc.photon.client.render.PhotonMaterialUniforms;
import com.lowdragmc.photon.client.render.PhotonPipelines;
import com.lowdragmc.photon.client.render.PhotonRenderKey;
import com.lowdragmc.photon.client.render.PhotonRenderTypes;
import com.lowdragmc.photon.client.shadergraph.PhotonShaderConstants;
import net.minecraft.resources.Identifier;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class MaterialRenderTypes {

    private record Key(Identifier texture, Identifier fragmentShader,
                       PhotonPipelines.ParticlePipelineKey pipelineKey,
                       PhotonMaterialUniforms.Values uniforms) {
    }

    private static final Map<Key, PhotonRenderKey> CACHE = new ConcurrentHashMap<>();

    private MaterialRenderTypes() {
    }

    public static PhotonRenderKey hdrParticle(Identifier texture, PhotonPipelines.ParticlePipelineKey pipelineKey) {
        return hdrParticle(texture, pipelineKey, PhotonMaterialUniforms.Values.DEFAULT);
    }

    public static PhotonRenderKey hdrParticle(Identifier texture, PhotonPipelines.ParticlePipelineKey pipelineKey,
                                         PhotonMaterialUniforms.Values uniforms) {
        return hdrParticle(texture, Photon.id("core/hdr_particle"), pipelineKey, uniforms);
    }

    public static PhotonRenderKey hdrParticle(Identifier texture, Identifier fragmentShader,
                                         PhotonPipelines.ParticlePipelineKey pipelineKey,
                                         PhotonMaterialUniforms.Values uniforms) {
        var key0 = pipelineKey.withSoftParticles(uniforms.usesSoftParticles())
                .withLitParticles(uniforms.usesLitParticles());
        return CACHE.computeIfAbsent(new Key(texture, fragmentShader, key0, uniforms), key -> {
            var pipeline = PhotonPipelines.hdrParticle(key.fragmentShader(), key.pipelineKey());
            var sceneSamplers = key.uniforms().usesSoftParticles()
                    ? List.of(PhotonShaderConstants.SCENE_DEPTH) : List.<String>of();
            var renderType = new PhotonRenderKey("photon_hdr_particle");
            PhotonMaterialUniforms.associate(renderType, key.uniforms());
            PhotonRenderTypes.registerDrawInfo(renderType, new PhotonRenderTypes.PhotonDrawInfo(
                    new PhotonRenderTypes.PhotonDrawInfo.Programs(pipeline),
                    new PhotonRenderTypes.PhotonDrawInfo.Bindings(
                            Map.of("Sampler0", key.texture()), sceneSamplers, null, null),
                    new PhotonRenderTypes.PhotonDrawInfo.InstancedRecipe(
                            key.pipelineKey(), key.fragmentShader(), null)));
            return renderType;
        });
    }

}
