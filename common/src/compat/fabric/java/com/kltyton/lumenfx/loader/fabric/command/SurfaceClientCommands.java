package com.kltyton.lumenfx.loader.fabric.command;

import com.kltyton.lumenfx.client.surface.command.EntitySurfaceDebugCommand;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

public final class SurfaceClientCommands {
    private SurfaceClientCommands() {}

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) ->
                EntitySurfaceDebugCommand.register(dispatcher, FabricClientCommandSource::sendFeedback));
    }
}
