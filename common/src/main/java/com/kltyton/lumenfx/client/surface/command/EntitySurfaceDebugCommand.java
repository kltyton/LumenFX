package com.kltyton.lumenfx.client.surface.command;

import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry;
import com.kltyton.lumenfx.client.surface.state.EntitySurfaceStateEvaluator;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import java.util.function.BiConsumer;
import net.minecraft.network.chat.Component;

/**
 * Client-side diagnostic and live-tuning command ({@code /lumenfx_surface}) for inspecting active
 * entity PBR surface profiles, toggling wetness/rain overrides, switching droplet styles
 * ({@code high_res_smooth} vs {@code pixel_aligned}), and dumping GPU-composited PBR maps.
 */
public final class EntitySurfaceDebugCommand<S> {
    private final BiConsumer<S, Component> feedback;

    private EntitySurfaceDebugCommand(BiConsumer<S, Component> feedback) {
        this.feedback = feedback;
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        register(dispatcher, (source, message) -> source.sendSuccess(() -> message, false));
    }

    public static <S> void register(CommandDispatcher<S> dispatcher, BiConsumer<S, Component> feedback) {
        new EntitySurfaceDebugCommand<>(feedback).registerTree(dispatcher);
    }

    private LiteralArgumentBuilder<S> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private <T> RequiredArgumentBuilder<S, T> argument(String name, ArgumentType<T> type) {
        return RequiredArgumentBuilder.argument(name, type);
    }

    private void registerTree(CommandDispatcher<S> dispatcher) {
        dispatcher.register(literal("lumenfx_surface")
                .then(literal("status").executes(ctx -> {
                    boolean iris = IrisSurfaceCompat.isIrisPresent();
                    boolean pack = IrisSurfaceCompat.isShaderPackInUse();
                    int profiles = EntitySurfaceProfileRegistry.profileCount();
                    int observed = EntitySurfaceCoordinator.observedEntityCount();
                    int slots = EntitySurfaceCoordinator.activeSlotCount();
                    int comps = EntitySurfaceCoordinator.lastCompositeCount();
                    DropletStyle styleOvr = EntitySurfaceCoordinator.globalDropletStyleOverride();
                    SurfaceBlockMergeConfig mergeOvr = EntitySurfaceOverlays.getBlockMergeOverride(null);
                    Float dbgWet = EntitySurfaceStateEvaluator.debugWetnessOverride();
                    Float dbgRain = EntitySurfaceStateEvaluator.debugRainOverride();

                    feedback.accept(ctx.getSource(), Component.literal(String.format(
                            "[LumenFX Surface] active=%s | mode=%s | iris=%s shaderpack=%s | profiles=%d | observed=%d slots=%d lastComposites=%d | wetnessOverride=%s rainOverride=%s | styleOverride=%s | blockMerge=%s",
                            EntitySurfaceCoordinator.isEnabled(),
                            EntitySurfaceCoordinator.isPerFragmentModeActive() ? "per_fragment_4k" : "texture_space",
                            iris, pack, profiles, observed, slots, comps,
                            dbgWet == null ? "auto" : String.format("%.2f", dbgWet),
                            dbgRain == null ? "auto" : String.format("%.2f", dbgRain),
                            styleOvr == null ? "profile" : styleOvr.name().toLowerCase(),
                            mergeOvr == null ? "profile(default:off)" : (mergeOvr.enabled() ? "ON(" + mergeOvr.scope().name().toLowerCase() + ")" : "OFF"))));

                    for (var rp : EntitySurfaceProfileRegistry.allProfiles()) {
                        var p = rp.profile();
                        var effMerge = EntitySurfaceOverlays.resolveEffectiveBlockMerge(p);
                        feedback.accept(ctx.getSource(), Component.literal(String.format(
                                "  profile %s (prio=%d, res=%d, style=%s, crispAlbedo=%s, blockMerge=%s, albedoOverride=%s)",
                                p.id(), p.priority(), p.resolution(), p.dropletStyle(), p.crispPixelAlbedo(),
                                effMerge.enabled() ? effMerge.scope().name().toLowerCase() : "off", p.albedoOverride())));
                    }
                    List<String> slotLines = EntitySurfaceCoordinator.describeActiveSlots();
                    for (String line : slotLines) {
                        feedback.accept(ctx.getSource(), Component.literal("  " + line));
                    }
                    return 1;
                }))
                .then(literal("wetness")
                        .then(literal("auto").executes(ctx -> {
                            EntitySurfaceOverlays.setDebugWetnessOverride(null, null);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Wetness override cleared (live weather/water physics active)."));
                            return 1;
                        }))
                        .then(argument("wetness", FloatArgumentType.floatArg(0.0f, 1.0f))
                                .executes(ctx -> {
                                    float w = FloatArgumentType.getFloat(ctx, "wetness");
                                    EntitySurfaceOverlays.setDebugWetnessOverride(w, null);
                                    feedback.accept(ctx.getSource(), Component.literal(String.format(
                                            "[LumenFX Surface] Forced wetness=%.2f (rainExposure=auto)", w)));
                                    warnIfInactive(ctx.getSource());
                                    return 1;
                                })
                                .then(argument("rainExposure", FloatArgumentType.floatArg(0.0f, 1.0f))
                                        .executes(ctx -> {
                                            float w = FloatArgumentType.getFloat(ctx, "wetness");
                                            float r = FloatArgumentType.getFloat(ctx, "rainExposure");
                                            EntitySurfaceOverlays.setDebugWetnessOverride(w, r);
                                            feedback.accept(ctx.getSource(), Component.literal(String.format(
                                                    "[LumenFX Surface] Forced wetness=%.2f rainExposure=%.2f", w, r)));
                                            warnIfInactive(ctx.getSource());
                                            return 1;
                                        }))))
                .then(literal("style")
                        .then(literal("auto").executes(ctx -> {
                            EntitySurfaceOverlays.setGlobalDropletStyleOverride(null);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Droplet style set to profile default."));
                            return 1;
                        }))
                        .then(literal("high_res_smooth").executes(ctx -> {
                            EntitySurfaceOverlays.setGlobalDropletStyleOverride(DropletStyle.HIGH_RES_SMOOTH);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Droplet style overridden to HIGH_RES_SMOOTH."));
                            return 1;
                        }))
                        .then(literal("pixel_aligned").executes(ctx -> {
                            EntitySurfaceOverlays.setGlobalDropletStyleOverride(DropletStyle.PIXEL_ALIGNED);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Droplet style overridden to PIXEL_ALIGNED."));
                            return 1;
                        })))
                .then(literal("merge")
                        .then(literal("auto").executes(ctx -> {
                            EntitySurfaceOverlays.setBlockMergeOverride(null, null);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Connected-block merge reset to profile default (OFF unless profile enables block_merge)."));
                            return 1;
                        }))
                        .then(literal("on").executes(ctx -> {
                            EntitySurfaceOverlays.setBlockMergeOverride(null, SurfaceBlockMergeConfig.DEFAULT_ENABLED);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Connected-block merge overridden ON (continuous 3D surface mode)."));
                            return 1;
                        }))
                        .then(literal("off").executes(ctx -> {
                            EntitySurfaceOverlays.setBlockMergeOverride(null, SurfaceBlockMergeConfig.DISABLED);
                            feedback.accept(ctx.getSource(), Component.literal("[LumenFX Surface] Connected-block merge overridden OFF (standard per-cube UV mode)."));
                            return 1;
                        })))
                .then(literal("dump")
                        .then(argument("slot", IntegerArgumentType.integer(0, EntitySurfaceCoordinator.MAX_POOL_SLOTS - 1))
                                .executes(ctx -> {
                                    int slotIdx = IntegerArgumentType.getInteger(ctx, "slot");
                                    Minecraft mc = Minecraft.getInstance();
                                    Path outDir = mc.gameDirectory.toPath().resolve("lumenfx_surface_dumps");
                                    mc.execute(() -> {
                                        try {
                                            boolean ok = EntitySurfaceCoordinator.dumpSlot(slotIdx, outDir);
                                            if (mc.player != null) {
                                                mc.player.sendSystemMessage(Component.literal(ok
                                                        ? "[LumenFX Surface] Dumped slot_" + slotIdx + " PBR maps to " + outDir
                                                        : "[LumenFX Surface] Slot " + slotIdx + " is empty / not rendered yet."));
                                            }
                                        } catch (Exception ex) {
                                            if (mc.player != null) {
                                                mc.player.sendSystemMessage(Component.literal(
                                                        "[LumenFX Surface] Dump failed: " + ex.getMessage()));
                                            }
                                        }
                                    });
                                    return 1;
                                }))));
    }

    private void warnIfInactive(S source) {
        if (EntitySurfaceProfileRegistry.profileCount() == 0 && !EntitySurfacePolicy.instance().mayGenerateFallback()) {
            feedback.accept(source, Component.literal(
                    "[LumenFX Surface] No entity profiles are active. Enable Vanilla Entity Materials or select universal surfaces in the client configuration."));
        } else if (!IrisSurfaceCompat.isShaderPackInUse()) {
            feedback.accept(source, Component.literal(
                    "[LumenFX Surface] Enable a shader pack with entity LabPBR support in Iris or Oculus to see surface changes."));
        }
    }
}
