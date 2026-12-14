package com.kltyton.lumenfx.host;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.datafixers.DataFixer;
import com.mojang.datafixers.DataFixerBuilder;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import java.io.DataInput;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Function;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.FiniteAudioStream;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NumericTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.valueproviders.SampledFloat;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.lwjgl.openal.SOFTCallbackBuffer;
import org.lwjgl.opengl.GL11C;

/** MC 1.21.1 host compatibility helpers (vehicles, chunks, NBT value accessors). */
public final class LumenMcCompat {

    public static boolean isVehicle(Entity entity) {
        return entity instanceof Boat || entity instanceof AbstractMinecart;
    }

    public static @Nullable ChunkAccess getFullChunk(ClientLevel level, int chunkX, int chunkZ) {
        return level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
    }

    public static String stringValue(StringTag tag) { return tag.getAsString(); }
    public static float floatValue(FloatTag tag) { return tag.getAsFloat(); }
    public static double doubleValue(DoubleTag tag) { return tag.getAsDouble(); }
    public static boolean getBooleanOr(CompoundTag tag, String key, boolean fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getBoolean(key) : fallback;
    }
    public static int getIntOr(CompoundTag tag, String key, int fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getInt(key) : fallback;
    }
    public static float getFloatOr(CompoundTag tag, String key, float fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getFloat(key) : fallback;
    }
    public static double getDoubleOr(CompoundTag tag, String key, double fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getDouble(key) : fallback;
    }
    public static String getStringOr(CompoundTag tag, String key, String fallback) {
        return tag.contains(key, Tag.TAG_STRING) ? tag.getString(key) : fallback;
    }
    public static CompoundTag getCompoundOrEmpty(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_COMPOUND) ? tag.getCompound(key) : new CompoundTag();
    }
    public static ListTag getListOrEmpty(CompoundTag tag, String key) {
        Tag raw = tag.get(key);
        return raw instanceof ListTag list ? list : new ListTag();
    }
    public static float listFloatOr(ListTag list, int index, float fallback) {
        return index >= 0 && index < list.size() ? list.getFloat(index) : fallback;
    }
    public static int listIntOr(ListTag list, int index, int fallback) {
        return index >= 0 && index < list.size() ? list.getInt(index) : fallback;
    }
    public static String listStringOr(ListTag list, int index, String fallback) {
        return index >= 0 && index < list.size() ? list.getString(index) : fallback;
    }
    public static CompoundTag listCompoundOrEmpty(ListTag list, int index) {
        return index >= 0 && index < list.size() ? list.getCompound(index) : new CompoundTag();
    }
    public static Set<String> keySet(CompoundTag tag) { return tag.getAllKeys(); }

    private static final SystemToast.SystemToastId LOAD_FAILURE_TOAST =
            new SystemToast.SystemToastId(10_000L);

    public static boolean canShowToast() {
        var mc = Minecraft.getInstance();
        return mc != null && mc.getToasts() != null;
    }

    public static void showEffectLoadFailureToast(Component title,
                                                  Component description) {
        var mc = Minecraft.getInstance();
        if (mc != null && mc.getToasts() != null) {
            SystemToast.addOrUpdate(
                    mc.getToasts(), LOAD_FAILURE_TOAST, title, description);
        }
    }

    public static void hideEffectLoadFailureToast() {
        var mc = Minecraft.getInstance();
        if (mc != null && mc.getToasts() != null) {
            SystemToast.forceHide(
                    mc.getToasts(), LOAD_FAILURE_TOAST);
        }
    }

    public static int extractRenderTargetWidth(Object target) {
        return target instanceof RenderTarget rt ? Math.max(1, rt.width) : 1;
    }

    public static int extractRenderTargetHeight(Object target) {
        return target instanceof RenderTarget rt ? Math.max(1, rt.height) : 1;
    }

    public static int extractRenderTargetColorGlId(Object target) {
        return target instanceof RenderTarget rt ? rt.getColorTextureId() : 0;
    }

    public static int extractRenderTargetDepthGlId(Object target) {
        return target instanceof RenderTarget rt ? rt.getDepthTextureId() : 0;
    }

    public static int extractRenderTargetFboGlId(Object target) {
        return target instanceof RenderTarget rt ? rt.frameBufferId : 0;
    }

    public static int extractTextureGlId(Object texture) {
        return texture instanceof AbstractTexture abs ? abs.getId() : 0;
    }

    public static int extractTextureWidth(Object texture) {
        int id = extractTextureGlId(texture);
        if (id <= 0) return 1;
        int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
        int w = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
        return Math.max(1, w);
    }

    public static int extractTextureHeight(Object texture) {
        int id = extractTextureGlId(texture);
        if (id <= 0) return 1;
        int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
        int h = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
        return Math.max(1, h);
    }

    public static Camera mainCamera() {
        return Minecraft.getInstance().gameRenderer.getMainCamera();
    }

    public static Vec3 mainCameraPosition() {
        return mainCamera().getPosition();
    }

    public static @Nullable Entity mainCameraEntity() {
        return mainCamera().getEntity();
    }

    public static boolean isLoadingOverlay() {
        var mc = Minecraft.getInstance();
        return mc.getOverlay() instanceof LoadingOverlay;
    }

    public static int getLightCoords(Level level, BlockPos pos) {
        return LevelRenderer.getLightColor(level, pos);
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
        return cam == null ? null : SectionPos.of(cam.getBlockPosition());
    }

    public static int landscapeViewDistance(Minecraft mc) {
        return mc.options.getEffectiveRenderDistance();
    }

    public static net.minecraft.client.particle.@Nullable SpriteSet particleSpriteSet(ResourceLocation id) {
        return Minecraft.getInstance().particleEngine.spriteSets.get(id);
    }

    public static DynamicTexture newDynamicTexture(String label, int width, int height, boolean zero) {
        return new DynamicTexture(width, height, zero);
    }

    public static void setNativePixelRgba(NativeImage pixels, int x, int y, int r, int g, int b, int a) {
        pixels.setPixelRGBA(x, y, ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF));
    }

    public static int readTextureBlurClamp(ResourceLocation location) {
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(location);
            if (res.isPresent()) {
                var sec = res.get().metadata().getSection(TextureMetadataSection.SERIALIZER);
                if (sec.isPresent()) {
                    return (sec.get().isBlur() ? 1 : 0) | (sec.get().isClamp() ? 2 : 0);
                }
            }
        } catch (Exception ignored) { }
        return 0;
    }

    public static @Nullable AutoCloseable decodeTexture(ResourceManager resources,
                                                        ResourceLocation location) {
        try {
            var res = resources.getResource(location).orElse(null);
            if (res == null) return null;
            try (var in = res.open()) {
                return NativeImage.read(in);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void uploadDecodedTexture(TextureManager textureManager,
                                            ResourceLocation location, AutoCloseable decoded) {
        if (!(decoded instanceof NativeImage img)) return;
        var texture = new DynamicTexture(img);
        textureManager.register(location, texture);
    }

    public static int minSection(Level level) { return level.getMinSection(); }
    public static int maxSectionExclusive(Level level) { return level.getMaxSection(); }
    public static int maxSectionInclusive(Level level) { return level.getMaxSection() - 1; }

    public static net.minecraft.sounds.@Nullable SoundEvent soundEvent(ResourceLocation id) {
        return BuiltInRegistries.SOUND_EVENT.get(id);
    }

    public static LumenGpuTextureView lightmapTextureView() {
        return LumenGpu.mcTextureView(
                Minecraft.getInstance().gameRenderer.lightTexture().lightTexture);
    }

    public static long getLongOr(CompoundTag tag, String key, long fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getLong(key) : fallback;
    }
    public static Optional<CompoundTag> getCompoundOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_COMPOUND) ? Optional.of(tag.getCompound(key)) : Optional.empty();
    }
    public static Optional<ListTag> getListOptional(CompoundTag tag, String key) {
        Tag raw = tag.get(key);
        return raw instanceof ListTag list ? Optional.of(list) : Optional.empty();
    }
    public static Optional<UUID> readUuid(CompoundTag tag, String key) {
        if (!tag.contains(key)) return Optional.empty();
        if (tag.hasUUID(key)) return Optional.of(tag.getUUID(key));
        if (tag.contains(key, Tag.TAG_STRING)) {
            try { return Optional.of(UUID.fromString(tag.getString(key))); }
            catch (IllegalArgumentException ignored) { return Optional.empty(); }
        }
        return Optional.empty();
    }
    public static void storeUuid(CompoundTag tag, String key, UUID uuid) {
        tag.putUUID(key, uuid);
    }
    public static int numericIntValue(NumericTag tag) { return tag.getAsInt(); }
    public static byte numericByteValue(NumericTag tag) { return tag.getAsByte(); }
    public static short numericShortValue(NumericTag tag) { return tag.getAsShort(); }
    public static long numericLongValue(NumericTag tag) { return tag.getAsLong(); }
    public static float numericFloatValue(NumericTag tag) { return tag.getAsFloat(); }
    public static double numericDoubleValue(NumericTag tag) { return tag.getAsDouble(); }
    public static String tagAsString(Tag tag) { return tag instanceof StringTag st ? st.getAsString() : ""; }
    public static Optional<String> getStringOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_STRING) ? Optional.of(tag.getString(key)) : Optional.empty();
    }
    public static Optional<Integer> getIntOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? Optional.of(tag.getInt(key)) : Optional.empty();
    }
    public static Optional<Float> getFloatOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? Optional.of(tag.getFloat(key)) : Optional.empty();
    }
    public static ListTag listListOrEmpty(ListTag list, int index) {
        return index >= 0 && index < list.size() && list.get(index) instanceof ListTag inner ? inner : new ListTag();
    }

    public static void setNativePixelArgb(NativeImage pixels, int x, int y, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        pixels.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
    }
    public static void setNativePixelAbgr(NativeImage pixels, int x, int y, int abgr) {
        pixels.setPixelRGBA(x, y, abgr);
    }
    public static DynamicTexture newDynamicTexture(String label, NativeImage image) {
        return new DynamicTexture(image);
    }
    public static VoxelShape occlusionShape(BlockState state) {
        return state.getOcclusionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    public static int chunkX(ChunkPos pos) { return pos.x; }
    public static int chunkZ(ChunkPos pos) { return pos.z; }
    public static int chunkMinY(ChunkAccess chunk) { return chunk.getMinBuildHeight(); }
    public static int chunkMaxY(ChunkAccess chunk) { return chunk.getMaxBuildHeight() - 1; }
    public static Executor backgroundExecutor(String name) { return Util.backgroundExecutor(); }
    public static Executor ioPool(String name) { return Util.ioPool(); }
    public static boolean playSound(SoundManager manager, SoundInstance voice) {
        manager.play(voice);
        return true;
    }
    public static ResourceLocation soundInstanceId(SoundInstance sound) { return sound.getLocation(); }
    public static ResourceLocation soundEventLocation(SoundEvent event) { return event.getLocation(); }
    public static float cameraYRot(Camera c) { return c.getYRot(); }
    public static Quaternionf cameraRotation(Camera c) { return c.rotation(); }
    public static Vec3 cameraPosition(Camera c) { return c.getPosition(); }
    public static float cameraFov(Camera c) { return 70.0f; }
    public static boolean canBeCollidedWith(Entity entity) { return entity.canBeCollidedWith(); }
    public static Direction nearestDirection(Vec3 vec) { return Direction.getNearest(vec.x, vec.y, vec.z); }
    public static float partialTick(Minecraft mc) { return mc.getTimer().getGameTimeDeltaPartialTick(false); }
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
            ResourceLocation id, SampledFloat volume,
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
