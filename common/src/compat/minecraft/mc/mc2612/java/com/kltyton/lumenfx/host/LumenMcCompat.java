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
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.datafixers.DataFixer;
import com.mojang.datafixers.DataFixerBuilder;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import java.io.DataInput;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Function;
import net.minecraft.client.Camera;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.FiniteAudioStream;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Util;
import net.minecraft.util.valueproviders.SampledFloat;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.lwjgl.openal.SOFTCallbackBuffer;

/** MC 26.1.2 host compatibility helpers (vehicles, chunks, NBT, toasts, GL texture/FBO extraction). */
public final class LumenMcCompat {
    private static final SystemToast.SystemToastId LOAD_FAILURE_TOAST =
            new SystemToast.SystemToastId(10_000L);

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
    public static Set<String> keySet(CompoundTag tag) { return tag.keySet(); }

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

    public static Camera mainCamera() {
        return Minecraft.getInstance().gameRenderer.getMainCamera();
    }

    public static Vec3 mainCameraPosition() {
        return mainCamera().position();
    }

    public static @Nullable Entity mainCameraEntity() {
        return mainCamera().entity();
    }

    public static boolean isLoadingOverlay() {
        var mc = Minecraft.getInstance();
        return mc.getOverlay() instanceof LoadingOverlay;
    }

    public static int getLightCoords(Level level, BlockPos pos) {
        return LevelRenderer.getLightCoords(level, pos);
    }

    public static @Nullable Object itemEntityTarget(LevelRenderer renderer) {
        return renderer.getItemEntityTarget();
    }

    public static @Nullable Object weatherTarget(LevelRenderer renderer) {
        return renderer.getWeatherTarget();
    }

    public static LumenGpuSampler chunkLayerSampler(LevelRenderer renderer) {
        return LumenGpu.getSamplerCache()
                .getClampToEdge(LumenFilterMode.NEAREST);
    }

    public static net.minecraft.core.@Nullable SectionPos landscapeCenterSection(Minecraft mc) {
        var cam = mainCamera();
        return cam == null ? null : SectionPos.of(cam.blockPosition());
    }

    public static int landscapeViewDistance(Minecraft mc) {
        return mc.options.getEffectiveRenderDistance();
    }

    public static net.minecraft.client.particle.@Nullable SpriteSet particleSpriteSet(Identifier id) {
        return Minecraft.getInstance().particleEngine.resourceManager.spriteSets.get(id);
    }

    public static DynamicTexture newDynamicTexture(String label, int width, int height, boolean zero) {
        return new DynamicTexture(() -> label, width, height, zero);
    }

    public static void setNativePixelRgba(NativeImage pixels, int x, int y, int r, int g, int b, int a) {
        pixels.setPixel(x, y, ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF));
    }

    public static int readTextureBlurClamp(Identifier location) {
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(location);
            if (res.isPresent()) {
                var sec = res.get().metadata().getSection(TextureMetadataSection.TYPE);
                if (sec.isPresent()) {
                    return (sec.get().blur() ? 1 : 0) | (sec.get().clamp() ? 2 : 0);
                }
            }
        } catch (Exception ignored) { }
        return 0;
    }

    public static @Nullable AutoCloseable decodeTexture(ResourceManager resources,
                                                        Identifier location) {
        try {
            return TextureContents.load(resources, location);
        } catch (FileNotFoundException e) {
            return TextureContents.createMissing();
        } catch (Exception e) {
            return TextureContents.createMissing();
        }
    }

    public static void uploadDecodedTexture(TextureManager textureManager,
                                            Identifier location, AutoCloseable decoded) {
        var contents = (TextureContents) decoded;
        var texture = new SimpleTexture(location);
        try {
            texture.apply(contents);
        } catch (RuntimeException | Error e) {
            texture.close();
            throw e;
        }
        textureManager.register(location, texture);
    }

    public static int minSection(Level level) { return level.getMinSectionY(); }
    public static int maxSectionExclusive(Level level) { return level.getMaxSectionY() + 1; }
    public static int maxSectionInclusive(Level level) { return level.getMaxSectionY(); }

    public static net.minecraft.sounds.@Nullable SoundEvent soundEvent(Identifier id) {
        return BuiltInRegistries.SOUND_EVENT.get(id)
                .map(Holder::value).orElse(null);
    }

    public static LumenGpuTextureView lightmapTextureView() {
        var view = Minecraft.getInstance().gameRenderer.lightmap();
        return LumenGpu.mcTextureView(view.texture());
    }

    public static long getLongOr(CompoundTag tag, String key, long fallback) { return tag.getLongOr(key, fallback); }
    public static Optional<CompoundTag> getCompoundOptional(CompoundTag tag, String key) { return tag.getCompound(key); }
    public static Optional<ListTag> getListOptional(CompoundTag tag, String key) { return tag.getList(key); }
    public static Optional<UUID> readUuid(CompoundTag tag, String key) {
        return tag.read(key, UUIDUtil.CODEC);
    }
    public static void storeUuid(CompoundTag tag, String key, UUID uuid) {
        tag.store(key, UUIDUtil.CODEC, uuid);
    }
    public static int numericIntValue(NumericTag tag) { return tag.intValue(); }
    public static byte numericByteValue(NumericTag tag) { return tag.byteValue(); }
    public static short numericShortValue(NumericTag tag) { return tag.shortValue(); }
    public static long numericLongValue(NumericTag tag) { return tag.longValue(); }
    public static float numericFloatValue(NumericTag tag) { return tag.floatValue(); }
    public static double numericDoubleValue(NumericTag tag) { return tag.doubleValue(); }
    public static String tagAsString(Tag tag) { return tag.asString().orElse(""); }
    public static Optional<String> getStringOptional(CompoundTag tag, String key) { return tag.getString(key); }
    public static Optional<Integer> getIntOptional(CompoundTag tag, String key) { return tag.getInt(key); }
    public static Optional<Float> getFloatOptional(CompoundTag tag, String key) { return tag.getFloat(key); }
    public static ListTag listListOrEmpty(ListTag list, int index) { return list.getListOrEmpty(index); }

    public static void setNativePixelArgb(NativeImage pixels, int x, int y, int argb) {
        pixels.setPixel(x, y, argb);
    }
    public static void setNativePixelAbgr(NativeImage pixels, int x, int y, int abgr) {
        pixels.setPixelABGR(x, y, abgr);
    }
    public static DynamicTexture newDynamicTexture(String label, NativeImage image) {
        return new DynamicTexture(() -> label, image);
    }
    public static VoxelShape occlusionShape(BlockState state) {
        return state.getOcclusionShape();
    }

    public static int chunkX(ChunkPos pos) { return pos.x(); }
    public static int chunkZ(ChunkPos pos) { return pos.z(); }
    public static int chunkMinY(ChunkAccess chunk) { return chunk.getMinY(); }
    public static int chunkMaxY(ChunkAccess chunk) { return chunk.getMaxY(); }
    public static Executor backgroundExecutor(String name) { return Util.backgroundExecutor().forName(name); }
    public static Executor ioPool(String name) { return Util.ioPool().forName(name); }
    public static boolean playSound(SoundManager manager, SoundInstance voice) {
        return manager.play(voice) != SoundEngine.PlayResult.NOT_STARTED;
    }
    public static Identifier soundInstanceId(SoundInstance sound) { return sound.getIdentifier(); }
    public static Identifier soundEventLocation(SoundEvent event) { return event.location(); }
    public static float cameraYRot(Camera c) { return c.yRot(); }
    public static Quaternionf cameraRotation(Camera c) { return c.rotation(); }
    public static Vec3 cameraPosition(Camera c) { return c.position(); }
    public static float cameraFov(Camera c) { return c.getFov(); }
    public static boolean canBeCollidedWith(Entity entity) { return entity.canBeCollidedWith(null); }
    public static Direction nearestDirection(Vec3 vec) { return Direction.getApproximateNearest(vec); }
    public static float partialTick(Minecraft mc) { return mc.getDeltaTracker().getGameTimeDeltaPartialTick(false); }
    public static boolean attachSoftCallbackBuffer(int buffer, int audioFormat, int sampleRate, long callback, long handle) {
        if (!org.lwjgl.openal.AL.getCapabilities().AL_SOFT_callback_buffer) return false;
        SOFTCallbackBuffer.nalBufferCallbackSOFT(buffer, audioFormat, sampleRate, callback, handle);
        return true;
    }
    public static Executor nonCriticalIoPool() { return Util.nonCriticalIoPool(); }
    public static FiniteAudioStream openOggStream(InputStream in) throws IOException {
        return new JOrbisAudioStream(in);
    }
    public static float tickRate(Level level) { return level.tickRateManager().tickrate(); }
    public static Sound createSound(
            Identifier id, SampledFloat volume,
            SampledFloat pitch, int weight,
            Sound.Type type, boolean stream, boolean preload, int attenuation) {
        return new Sound(id, volume, pitch, weight, type, stream, preload, attenuation);
    }
    public static CompoundTag readCompressedNbt(InputStream in) throws IOException {
        return NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
    }
    public static CompoundTag readNbt(DataInput in, long maxBytes) throws IOException {
        return NbtIo.read(in, NbtAccounter.create(maxBytes));
    }
    public static DataFixer buildDataFixer(DataFixerBuilder builder) {
        return builder.build().fixer();
    }
    public static <K, V> Codec<V> dispatchCodec(
            Codec<K> keyCodec,
            Function<? super V, ? extends K> type,
            Function<? super K, ? extends MapCodec<? extends V>> codec) {
        return keyCodec.dispatch(type, codec);
    }
    public static ClipContext emptyClipContext(
            Vec3 start, Vec3 end,
            ClipContext.Block block) {
        return new ClipContext(start, end, block,
                ClipContext.Fluid.NONE,
                CollisionContext.empty());
    }
    public static ClipContext destructibleClipContext(
            Vec3 start, Vec3 end,
            ClipContext.Block block) {
        return new ClipContext(start, end, block,
                ClipContext.Fluid.NONE,
                CollisionContext.empty()) {
            @Override
            public VoxelShape getBlockShape(
                    BlockState state,
                    BlockGetter level, BlockPos position) {
                return state.getDestroySpeed(level, position) < 0
                        ? Shapes.empty()
                        : super.getBlockShape(state, level, position);
            }
        };
    }
}
