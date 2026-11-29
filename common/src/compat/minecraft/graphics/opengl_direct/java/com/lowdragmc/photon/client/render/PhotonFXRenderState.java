/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.host.LumenCameraState;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

/** Cross-version Photon batch collector for MC 1.20.1 / 1.21.1 / 26.1.2 OpenGL direct runtime. */
public final class PhotonFXRenderState {
    private final List<PhotonBakeTask> tasks = new ArrayList<>();
    private float partialTick;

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
