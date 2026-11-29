package com.lowdragmc.photon.client.gameobject;

import javax.annotation.Nonnull;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;

/** MC 26.2/26.3 Particle bridge (overrides getGroup and getLightCoords). */
public abstract class PhotonBaseParticle extends Particle {
    protected PhotonBaseParticle(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    protected abstract int photonLightCoords(float partialTick);

    @Nonnull
    protected abstract ParticleRenderType photonRenderType();

    @Override
    protected int getLightCoords(float partialTick) {
        return photonLightCoords(partialTick);
    }

    @Override
    @Nonnull
    public ParticleRenderType getGroup() {
        return photonRenderType();
    }
}
