package com.kltyton.lumenfx.loader.neoforge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.event.WorldFxClientEvents;
import com.kltyton.lumenfx.loader.neoforge.resource.VanillaSurfacePack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(value = LumenFx.MOD_ID, dist = Dist.CLIENT)
public final class LumenFxNeoForgeClientMod {
    public LumenFxNeoForgeClientMod(IEventBus modBus) {
        modBus.addListener(VanillaSurfacePack::register);
        WorldFxClientEvents.ensureInitialized();
    }
}
