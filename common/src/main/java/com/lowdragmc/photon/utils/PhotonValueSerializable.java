package com.lowdragmc.photon.utils;

import com.kltyton.lumenfx.host.valueio.LumenValueInput;
import com.kltyton.lumenfx.host.valueio.LumenValueOutput;

/** Self-contained ValueIO serialization contract when running without external NeoForge/LDLib2. */
public interface PhotonValueSerializable {
    void serialize(LumenValueOutput output);

    void deserialize(LumenValueInput input);
}
