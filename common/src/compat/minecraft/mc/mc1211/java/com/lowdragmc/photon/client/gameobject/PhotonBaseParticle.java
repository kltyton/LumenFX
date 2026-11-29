package com.lowdragmc.photon.client.gameobject;

import javax.annotation.Nonnull;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;

/** MC 1.21.1 Particle bridge (overrides getRenderType and getLightColor). */
public abstract class PhotonBaseParticle extends Particle {
    protected PhotonBaseParticle(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    protected abstract int photonLightCoords(float partialTick);

    @Nonnull
    protected abstract ParticleRenderType photonRenderType();

    @Override
    protected int getLightColor(float partialTick) {
        return photonLightCoords(partialTick);
    }

    @Override
    @Nonnull
    public ParticleRenderType getRenderType() {
        return photonRenderType();
    }

    @Override
    public void render(com.mojang.blaze3d.vertex.VertexConsumer buffer, net.minecraft.client.Camera camera, float partialTicks) {
        // Rendered through LumenFX's unified PhotonWorldRenderState / LumenGpu pipeline.
    }
}
