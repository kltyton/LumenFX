package com.kltyton.lumenfx.loader.neoforge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.event.WorldFxClientEvents;
import com.kltyton.lumenfx.loader.neoforge.resource.VanillaSurfacePack;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(value = LumenFx.MOD_ID, dist = Dist.CLIENT)
public final class LumenFxNeoForgeClientMod {
    public LumenFxNeoForgeClientMod(IEventBus modBus) {
        modBus.addListener(VanillaSurfacePack::register);
        NeoForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> EntitySurfaceCoordinator.shutdown());
        WorldFxClientEvents.ensureInitialized();
    }
}
