package com.kltyton.lumenfx.client.render.niagara.visibility;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.api.client.EffectHandle;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

final class NiagaraRenderVisibilityTest {
    @Test
    void delayedFenceCannotCreditParkedOrReusedComponents() {
        EffectHandle original = new EffectHandle(Vec3.ZERO);
        EffectHandle replacement = new EffectHandle(Vec3.ZERO);
        assertTrue(NiagaraRenderVisibility.acceptsReadback(original, 7, original, 7));
        assertFalse(NiagaraRenderVisibility.acceptsReadback(original, 7, original, 8));
        assertFalse(NiagaraRenderVisibility.acceptsReadback(original, 7, replacement, 7));
        original.invalidate();
        assertFalse(NiagaraRenderVisibility.acceptsReadback(original, 7, original, 7));
        assertFalse(NiagaraRenderVisibility.acceptsReadback(original, 7, null, 8));
        assertFalse(NiagaraRenderVisibility.acceptsReadback(original, 7, replacement, 8));
        assertTrue(NiagaraRenderVisibility.acceptsReadback(replacement, 8, replacement, 8));
    }
}
