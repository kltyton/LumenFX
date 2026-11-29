/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;

/** Evicts expired material pipelines and retires their unshared shaders behind the device fence. */
final class PhotonPipelineReleases {
    private PhotonPipelineReleases() {}

    static void release(LumenRenderPipeline pipeline) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device != null) {
            device.releasePipeline(pipeline);
        }
    }

    static void onResourceReload() {
        var device = LumenGpu.tryGetDevice();
        if (device != null && !device.isVulkan()) {
            // DirectGL clears its own pipeline cache on reload; Blaze3D ShaderManager handles 26.2/26.3.
        }
    }
}
