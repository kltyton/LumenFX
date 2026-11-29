/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.host.LumenCameraState;
import com.lowdragmc.photon.client.fx.VanillaParticleHost;
import com.lowdragmc.photon.client.gameobject.FXObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * Cross-version Photon batch collector and live {@link FXObject} tracker for MC 1.20.1 / 1.21.1 / 26.1.2
 * DirectGL runtime (equivalent to {@code PhotonParticleGroup} on 26.2+).
 */
public final class PhotonFXRenderState {
    private static final Set<FXObject> LIVE_OBJECTS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final PhotonFXRenderState SHARED_STATE = new PhotonFXRenderState();
    private static int lastHostGeneration = -1;

    private final List<PhotonBakeTask> tasks = new ArrayList<>();
    private float partialTick;

    public static void onObjectEmitted(FXObject object) {
        int gen = VanillaParticleHost.INSTANCE.generation();
        if (lastHostGeneration != gen) {
            LIVE_OBJECTS.clear();
            lastHostGeneration = gen;
        }
        LIVE_OBJECTS.add(object);
    }

    public static void clearLiveObjects() {
        LIVE_OBJECTS.clear();
        SHARED_STATE.clear();
    }

    @Nullable
    public static PhotonWorldRenderState.Frame extractLiveFrame(
            @Nullable ClientLevel activeLevel,
            @Nullable Camera camera,
            LumenCameraState camState,
            float partialTick) {
        int gen = VanillaParticleHost.INSTANCE.generation();
        if (lastHostGeneration != gen) {
            LIVE_OBJECTS.clear();
            lastHostGeneration = gen;
        }
        if (LIVE_OBJECTS.isEmpty() || camera == null) {
            return null;
        }
        List<FXObject> snapshot = new ArrayList<>(LIVE_OBJECTS.size());
        var it = LIVE_OBJECTS.iterator();
        while (it.hasNext()) {
            FXObject obj = it.next();
            if (!obj.isAlive() || (activeLevel != null && obj.getLevel() != null && obj.getLevel() != activeLevel)) {
                it.remove();
                continue;
            }
            snapshot.add(obj);
        }
        if (snapshot.isEmpty()) {
            return null;
        }
        SHARED_STATE.clear();
        SHARED_STATE.partialTick(partialTick);
        for (int i = 0; i < snapshot.size(); i++) {
            snapshot.get(i).extractFrame(partialTick);
        }
        for (int i = 0; i < snapshot.size(); i++) {
            FXObject obj = snapshot.get(i);
            if (!(obj instanceof ParticleRenderSource emitter) || !obj.isVisible()) {
                continue;
            }
            emitter.extractBatches(SHARED_STATE, camera, partialTick);
        }
        return SHARED_STATE.frame(camState);
    }

    public void partialTick(float value) {
        this.partialTick = value;
    }

    public void defer(PhotonBakeTask task) {
        tasks.add(task);
    }

    @Nullable
    public PhotonWorldRenderState.Frame frame(LumenCameraState camera) {
        return tasks.isEmpty() ? null : new PhotonWorldRenderState.Frame(List.copyOf(tasks), camera, partialTick);
    }

    public void clear() {
        tasks.clear();
    }
}
