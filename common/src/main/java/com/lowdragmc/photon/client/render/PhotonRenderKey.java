/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

/**
 * Version-independent opaque identity key for Photon material draw layers (replacing MC's RenderType
 * in Photon's internal draw-info and uniform caches).
 */
public final class PhotonRenderKey {
    private final String name;

    public PhotonRenderKey(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return "PhotonRenderKey[" + name + "]";
    }
}
