package com.kltyton.lumenfx.host;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

/** MC 26.1.2 host compatibility helpers (vehicles, chunks, NBT, toasts, GL texture/FBO extraction). */
public final class LumenMcCompat {
    private static final SystemToast.SystemToastId LOAD_FAILURE_TOAST =
            new SystemToast.SystemToastId(10_000L);

    private LumenMcCompat() { }

    public static boolean isVehicle(Entity entity) {
        return entity instanceof AbstractBoat || entity instanceof AbstractMinecart;
    }

    public static @Nullable ChunkAccess getFullChunk(ClientLevel level, int chunkX, int chunkZ) {
        return level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
    }

    public static String stringValue(StringTag tag) { return tag.value(); }
    public static float floatValue(FloatTag tag) { return tag.value(); }
    public static double doubleValue(DoubleTag tag) { return tag.value(); }
    public static boolean getBooleanOr(CompoundTag tag, String key, boolean fallback) { return tag.getBooleanOr(key, fallback); }
    public static int getIntOr(CompoundTag tag, String key, int fallback) { return tag.getIntOr(key, fallback); }
    public static float getFloatOr(CompoundTag tag, String key, float fallback) { return tag.getFloatOr(key, fallback); }
    public static double getDoubleOr(CompoundTag tag, String key, double fallback) { return tag.getDoubleOr(key, fallback); }
    public static String getStringOr(CompoundTag tag, String key, String fallback) { return tag.getStringOr(key, fallback); }
    public static CompoundTag getCompoundOrEmpty(CompoundTag tag, String key) { return tag.getCompoundOrEmpty(key); }
    public static ListTag getListOrEmpty(CompoundTag tag, String key) { return tag.getListOrEmpty(key); }
    public static float listFloatOr(ListTag list, int index, float fallback) { return list.getFloatOr(index, fallback); }
    public static int listIntOr(ListTag list, int index, int fallback) { return list.getIntOr(index, fallback); }
    public static String listStringOr(ListTag list, int index, String fallback) { return list.getStringOr(index, fallback); }
    public static CompoundTag listCompoundOrEmpty(ListTag list, int index) { return list.getCompoundOrEmpty(index); }
    public static java.util.Set<String> keySet(CompoundTag tag) { return tag.keySet(); }

    public static boolean canShowToast() {
        var mc = Minecraft.getInstance();
        return mc != null && mc.getToastManager() != null;
    }

    public static void showEffectLoadFailureToast(Component title, Component description) {
        var mc = Minecraft.getInstance();
        if (mc != null && mc.getToastManager() != null) {
            SystemToast.addOrUpdate(mc.getToastManager(), LOAD_FAILURE_TOAST, title, description);
        }
    }

    public static void hideEffectLoadFailureToast() {
        var mc = Minecraft.getInstance();
        if (mc != null && mc.getToastManager() != null) {
            SystemToast.forceHide(mc.getToastManager(), LOAD_FAILURE_TOAST);
        }
    }

    public static int extractRenderTargetWidth(Object target) {
        return target instanceof RenderTarget rt ? Math.max(1, rt.width) : 1;
    }

    public static int extractRenderTargetHeight(Object target) {
        return target instanceof RenderTarget rt ? Math.max(1, rt.height) : 1;
    }

    public static int extractRenderTargetColorGlId(Object target) {
        if (target instanceof RenderTarget rt) {
            GpuTexture color = rt.getColorTexture();
            if (color instanceof GlTexture gl) return gl.glId();
        }
        return 0;
    }

    public static int extractRenderTargetDepthGlId(Object target) {
        if (target instanceof RenderTarget rt) {
            GpuTexture depth = rt.getDepthTexture();
            if (depth instanceof GlTexture gl) return gl.glId();
        }
        return 0;
    }

    public static int extractRenderTargetFboGlId(Object target) {
        return 0;
    }

    public static int extractTextureGlId(Object texture) {
        if (texture instanceof AbstractTexture abs) {
            GpuTexture gpu = abs.getTexture();
            if (gpu instanceof GlTexture gl) return gl.glId();
        } else if (texture instanceof GlTexture gl) {
            return gl.glId();
        }
        return 0;
    }

    public static int extractTextureWidth(Object texture) {
        if (texture instanceof AbstractTexture abs) {
            GpuTexture gpu = abs.getTexture();
            if (gpu != null) return Math.max(1, gpu.getWidth(0));
        } else if (texture instanceof GpuTexture gpu) {
            return Math.max(1, gpu.getWidth(0));
        }
        return 1;
    }

    public static int extractTextureHeight(Object texture) {
        if (texture instanceof AbstractTexture abs) {
            GpuTexture gpu = abs.getTexture();
            if (gpu != null) return Math.max(1, gpu.getHeight(0));
        } else if (texture instanceof GpuTexture gpu) {
            return Math.max(1, gpu.getHeight(0));
        }
        return 1;
    }

    public static net.minecraft.client.Camera mainCamera() {
        return Minecraft.getInstance().gameRenderer.getMainCamera();
    }

    public static net.minecraft.world.phys.Vec3 mainCameraPosition() {
        return mainCamera().position();
    }

    public static @Nullable Entity mainCameraEntity() {
        return mainCamera().entity();
    }

    public static boolean isLoadingOverlay() {
        var mc = Minecraft.getInstance();
        return mc.getOverlay() instanceof net.minecraft.client.gui.screens.LoadingOverlay;
    }

    public static int getLightCoords(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        return net.minecraft.client.renderer.LevelRenderer.getLightCoords(level, pos);
    }

    public static @Nullable Object itemEntityTarget(net.minecraft.client.renderer.LevelRenderer renderer) {
        return renderer.getItemEntityTarget();
    }

    public static @Nullable Object weatherTarget(net.minecraft.client.renderer.LevelRenderer renderer) {
        return renderer.getWeatherTarget();
    }

    public static com.kltyton.lumenfx.gpu.texture.LumenGpuSampler chunkLayerSampler(net.minecraft.client.renderer.LevelRenderer renderer) {
        return com.kltyton.lumenfx.gpu.LumenGpu.getSamplerCache()
                .getClampToEdge(com.kltyton.lumenfx.gpu.texture.LumenFilterMode.NEAREST);
    }

    public static net.minecraft.core.@Nullable SectionPos landscapeCenterSection(Minecraft mc) {
        var cam = mainCamera();
        return cam == null ? null : net.minecraft.core.SectionPos.of(cam.blockPosition());
    }

    public static int landscapeViewDistance(Minecraft mc) {
        return mc.options.getEffectiveRenderDistance();
    }

    public static net.minecraft.client.particle.@Nullable SpriteSet particleSpriteSet(net.minecraft.resources.Identifier id) {
        return Minecraft.getInstance().particleEngine.resourceManager.spriteSets.get(id);
    }

    public static net.minecraft.client.renderer.texture.DynamicTexture newDynamicTexture(String label, int width, int height, boolean zero) {
        return new net.minecraft.client.renderer.texture.DynamicTexture(() -> label, width, height, zero);
    }

    public static void setNativePixelRgba(com.mojang.blaze3d.platform.NativeImage pixels, int x, int y, int r, int g, int b, int a) {
        pixels.setPixel(x, y, ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF));
    }

    public static int readTextureBlurClamp(net.minecraft.resources.Identifier location) {
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(location);
            if (res.isPresent()) {
                var sec = res.get().metadata().getSection(net.minecraft.client.resources.metadata.texture.TextureMetadataSection.TYPE);
                if (sec.isPresent()) {
                    return (sec.get().blur() ? 1 : 0) | (sec.get().clamp() ? 2 : 0);
                }
            }
        } catch (Exception ignored) { }
        return 0;
    }

    public static @Nullable AutoCloseable decodeTexture(net.minecraft.server.packs.resources.ResourceManager resources,
                                                        net.minecraft.resources.Identifier location) {
        try {
            return net.minecraft.client.renderer.texture.TextureContents.load(resources, location);
        } catch (java.io.FileNotFoundException e) {
            return net.minecraft.client.renderer.texture.TextureContents.createMissing();
        } catch (Exception e) {
            return net.minecraft.client.renderer.texture.TextureContents.createMissing();
        }
    }

    public static void uploadDecodedTexture(net.minecraft.client.renderer.texture.TextureManager textureManager,
                                            net.minecraft.resources.Identifier location, AutoCloseable decoded) {
        var contents = (net.minecraft.client.renderer.texture.TextureContents) decoded;
        var texture = new net.minecraft.client.renderer.texture.SimpleTexture(location);
        try {
            texture.apply(contents);
        } catch (RuntimeException | Error e) {
            texture.close();
            throw e;
        }
        textureManager.register(location, texture);
    }

    public static int minSection(net.minecraft.world.level.Level level) { return level.getMinSectionY(); }
    public static int maxSectionExclusive(net.minecraft.world.level.Level level) { return level.getMaxSectionY() + 1; }
    public static int maxSectionInclusive(net.minecraft.world.level.Level level) { return level.getMaxSectionY(); }

    public static net.minecraft.sounds.@Nullable SoundEvent soundEvent(net.minecraft.resources.Identifier id) {
        return net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.get(id)
                .map(net.minecraft.core.Holder::value).orElse(null);
    }

    public static com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView lightmapTextureView() {
        var view = Minecraft.getInstance().gameRenderer.lightmap();
        return com.kltyton.lumenfx.gpu.LumenGpu.mcTextureView(view.texture());
    }

    public static long getLongOr(CompoundTag tag, String key, long fallback) { return tag.getLongOr(key, fallback); }
    public static java.util.Optional<CompoundTag> getCompoundOptional(CompoundTag tag, String key) { return tag.getCompound(key); }
    public static java.util.Optional<ListTag> getListOptional(CompoundTag tag, String key) { return tag.getList(key); }
    public static java.util.Optional<java.util.UUID> readUuid(CompoundTag tag, String key) {
        return tag.read(key, net.minecraft.core.UUIDUtil.CODEC);
    }
    public static void storeUuid(CompoundTag tag, String key, java.util.UUID uuid) {
        tag.store(key, net.minecraft.core.UUIDUtil.CODEC, uuid);
    }
    public static int numericIntValue(net.minecraft.nbt.NumericTag tag) { return tag.intValue(); }
    public static byte numericByteValue(net.minecraft.nbt.NumericTag tag) { return tag.byteValue(); }
    public static short numericShortValue(net.minecraft.nbt.NumericTag tag) { return tag.shortValue(); }
    public static long numericLongValue(net.minecraft.nbt.NumericTag tag) { return tag.longValue(); }
    public static float numericFloatValue(net.minecraft.nbt.NumericTag tag) { return tag.floatValue(); }
    public static double numericDoubleValue(net.minecraft.nbt.NumericTag tag) { return tag.doubleValue(); }
    public static String tagAsString(net.minecraft.nbt.Tag tag) { return tag.asString().orElse(""); }
    public static java.util.Optional<String> getStringOptional(CompoundTag tag, String key) { return tag.getString(key); }
    public static java.util.Optional<Integer> getIntOptional(CompoundTag tag, String key) { return tag.getInt(key); }
    public static java.util.Optional<Float> getFloatOptional(CompoundTag tag, String key) { return tag.getFloat(key); }
    public static ListTag listListOrEmpty(ListTag list, int index) { return list.getListOrEmpty(index); }

    public static void setNativePixelArgb(com.mojang.blaze3d.platform.NativeImage pixels, int x, int y, int argb) {
        pixels.setPixel(x, y, argb);
    }
    public static void setNativePixelAbgr(com.mojang.blaze3d.platform.NativeImage pixels, int x, int y, int abgr) {
        pixels.setPixelABGR(x, y, abgr);
    }
    public static net.minecraft.client.renderer.texture.DynamicTexture newDynamicTexture(String label, com.mojang.blaze3d.platform.NativeImage image) {
        return new net.minecraft.client.renderer.texture.DynamicTexture(() -> label, image);
    }
    public static net.minecraft.world.phys.shapes.VoxelShape occlusionShape(net.minecraft.world.level.block.state.BlockState state) {
        return state.getOcclusionShape();
    }

    public static int chunkX(net.minecraft.world.level.ChunkPos pos) { return pos.x(); }
    public static int chunkZ(net.minecraft.world.level.ChunkPos pos) { return pos.z(); }
    public static int chunkMinY(ChunkAccess chunk) { return chunk.getMinY(); }
    public static int chunkMaxY(ChunkAccess chunk) { return chunk.getMaxY(); }
    public static java.util.concurrent.Executor backgroundExecutor(String name) { return net.minecraft.util.Util.backgroundExecutor().forName(name); }
    public static java.util.concurrent.Executor ioPool(String name) { return net.minecraft.util.Util.ioPool().forName(name); }
    public static boolean playSound(net.minecraft.client.sounds.SoundManager manager, net.minecraft.client.resources.sounds.SoundInstance voice) {
        return manager.play(voice) != net.minecraft.client.sounds.SoundEngine.PlayResult.NOT_STARTED;
    }
    public static net.minecraft.resources.Identifier soundInstanceId(net.minecraft.client.resources.sounds.SoundInstance sound) { return sound.getIdentifier(); }
    public static net.minecraft.resources.Identifier soundEventLocation(net.minecraft.sounds.SoundEvent event) { return event.location(); }
    public static float cameraYRot(net.minecraft.client.Camera c) { return c.yRot(); }
    public static org.joml.Quaternionf cameraRotation(net.minecraft.client.Camera c) { return c.rotation(); }
    public static net.minecraft.world.phys.Vec3 cameraPosition(net.minecraft.client.Camera c) { return c.position(); }
    public static float cameraFov(net.minecraft.client.Camera c) { return c.getFov(); }
    public static boolean canBeCollidedWith(Entity entity) { return entity.canBeCollidedWith(null); }
    public static net.minecraft.core.Direction nearestDirection(net.minecraft.world.phys.Vec3 vec) { return net.minecraft.core.Direction.getApproximateNearest(vec); }
    public static float partialTick(Minecraft mc) { return mc.getDeltaTracker().getGameTimeDeltaPartialTick(false); }
    public static boolean attachSoftCallbackBuffer(int buffer, int audioFormat, int sampleRate, long callback, long handle) {
        if (!org.lwjgl.openal.AL.getCapabilities().AL_SOFT_callback_buffer) return false;
        org.lwjgl.openal.SOFTCallbackBuffer.nalBufferCallbackSOFT(buffer, audioFormat, sampleRate, callback, handle);
        return true;
    }
    public static java.util.concurrent.Executor nonCriticalIoPool() { return net.minecraft.util.Util.nonCriticalIoPool(); }
    public static net.minecraft.client.sounds.FiniteAudioStream openOggStream(java.io.InputStream in) throws java.io.IOException {
        return new net.minecraft.client.sounds.JOrbisAudioStream(in);
    }
    public static float tickRate(net.minecraft.world.level.Level level) { return level.tickRateManager().tickrate(); }
    public static net.minecraft.client.resources.sounds.Sound createSound(
            net.minecraft.resources.Identifier id, net.minecraft.util.valueproviders.SampledFloat volume,
            net.minecraft.util.valueproviders.SampledFloat pitch, int weight,
            net.minecraft.client.resources.sounds.Sound.Type type, boolean stream, boolean preload, int attenuation) {
        return new net.minecraft.client.resources.sounds.Sound(id, volume, pitch, weight, type, stream, preload, attenuation);
    }
    public static CompoundTag readCompressedNbt(java.io.InputStream in) throws java.io.IOException {
        return net.minecraft.nbt.NbtIo.readCompressed(in, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
    }
    public static CompoundTag readNbt(java.io.DataInput in, long maxBytes) throws java.io.IOException {
        return net.minecraft.nbt.NbtIo.read(in, net.minecraft.nbt.NbtAccounter.create(maxBytes));
    }
    public static com.mojang.datafixers.DataFixer buildDataFixer(com.mojang.datafixers.DataFixerBuilder builder) {
        return builder.build().fixer();
    }
    public static <K, V> com.mojang.serialization.Codec<V> dispatchCodec(
            com.mojang.serialization.Codec<K> keyCodec,
            java.util.function.Function<? super V, ? extends K> type,
            java.util.function.Function<? super K, ? extends com.mojang.serialization.MapCodec<? extends V>> codec) {
        return keyCodec.dispatch(type, codec);
    }
    public static net.minecraft.world.level.ClipContext emptyClipContext(
            net.minecraft.world.phys.Vec3 start, net.minecraft.world.phys.Vec3 end,
            net.minecraft.world.level.ClipContext.Block block) {
        return new net.minecraft.world.level.ClipContext(start, end, block,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty());
    }
    public static net.minecraft.world.level.ClipContext destructibleClipContext(
            net.minecraft.world.phys.Vec3 start, net.minecraft.world.phys.Vec3 end,
            net.minecraft.world.level.ClipContext.Block block) {
        return new net.minecraft.world.level.ClipContext(start, end, block,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty()) {
            @Override
            public net.minecraft.world.phys.shapes.VoxelShape getBlockShape(
                    net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos position) {
                return state.getDestroySpeed(level, position) < 0
                        ? net.minecraft.world.phys.shapes.Shapes.empty()
                        : super.getBlockShape(state, level, position);
            }
        };
    }
}
