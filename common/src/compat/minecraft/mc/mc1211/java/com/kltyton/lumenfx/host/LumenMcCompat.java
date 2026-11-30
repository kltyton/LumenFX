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

/** MC 1.21.1 host compatibility helpers (vehicles, chunks, NBT value accessors). */
public final class LumenMcCompat {
    private LumenMcCompat() { }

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
    public static java.util.Set<String> keySet(CompoundTag tag) { return tag.getAllKeys(); }

    private static final net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId LOAD_FAILURE_TOAST =
            new net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId(10_000L);

    public static boolean canShowToast() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc != null && mc.getToasts() != null;
    }

    public static void showEffectLoadFailureToast(net.minecraft.network.chat.Component title,
                                                  net.minecraft.network.chat.Component description) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc != null && mc.getToasts() != null) {
            net.minecraft.client.gui.components.toasts.SystemToast.addOrUpdate(
                    mc.getToasts(), LOAD_FAILURE_TOAST, title, description);
        }
    }

    public static void hideEffectLoadFailureToast() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc != null && mc.getToasts() != null) {
            net.minecraft.client.gui.components.toasts.SystemToast.forceHide(
                    mc.getToasts(), LOAD_FAILURE_TOAST);
        }
    }

    public static int extractRenderTargetWidth(Object target) {
        return target instanceof com.mojang.blaze3d.pipeline.RenderTarget rt ? Math.max(1, rt.width) : 1;
    }

    public static int extractRenderTargetHeight(Object target) {
        return target instanceof com.mojang.blaze3d.pipeline.RenderTarget rt ? Math.max(1, rt.height) : 1;
    }

    public static int extractRenderTargetColorGlId(Object target) {
        return target instanceof com.mojang.blaze3d.pipeline.RenderTarget rt ? rt.getColorTextureId() : 0;
    }

    public static int extractRenderTargetDepthGlId(Object target) {
        return target instanceof com.mojang.blaze3d.pipeline.RenderTarget rt ? rt.getDepthTextureId() : 0;
    }

    public static int extractRenderTargetFboGlId(Object target) {
        return target instanceof com.mojang.blaze3d.pipeline.RenderTarget rt ? rt.frameBufferId : 0;
    }

    public static int extractTextureGlId(Object texture) {
        return texture instanceof net.minecraft.client.renderer.texture.AbstractTexture abs ? abs.getId() : 0;
    }

    public static int extractTextureWidth(Object texture) {
        int id = extractTextureGlId(texture);
        if (id <= 0) return 1;
        int prev = org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, id);
        int w = org.lwjgl.opengl.GL11C.glGetTexLevelParameteri(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11C.GL_TEXTURE_WIDTH);
        org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, prev);
        return Math.max(1, w);
    }

    public static int extractTextureHeight(Object texture) {
        int id = extractTextureGlId(texture);
        if (id <= 0) return 1;
        int prev = org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, id);
        int h = org.lwjgl.opengl.GL11C.glGetTexLevelParameteri(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11C.GL_TEXTURE_HEIGHT);
        org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, prev);
        return Math.max(1, h);
    }

    public static net.minecraft.client.Camera mainCamera() {
        return net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera();
    }

    public static net.minecraft.world.phys.Vec3 mainCameraPosition() {
        return mainCamera().getPosition();
    }

    public static @Nullable Entity mainCameraEntity() {
        return mainCamera().getEntity();
    }

    public static boolean isLoadingOverlay() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc.getOverlay() instanceof net.minecraft.client.gui.screens.LoadingOverlay;
    }

    public static int getLightCoords(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        return net.minecraft.client.renderer.LevelRenderer.getLightColor(level, pos);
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

    public static net.minecraft.core.@Nullable SectionPos landscapeCenterSection(net.minecraft.client.Minecraft mc) {
        var cam = mainCamera();
        return cam == null ? null : net.minecraft.core.SectionPos.of(cam.getBlockPosition());
    }

    public static int landscapeViewDistance(net.minecraft.client.Minecraft mc) {
        return mc.options.getEffectiveRenderDistance();
    }

    public static net.minecraft.client.particle.@Nullable SpriteSet particleSpriteSet(net.minecraft.resources.ResourceLocation id) {
        return net.minecraft.client.Minecraft.getInstance().particleEngine.spriteSets.get(id);
    }

    public static net.minecraft.client.renderer.texture.DynamicTexture newDynamicTexture(String label, int width, int height, boolean zero) {
        return new net.minecraft.client.renderer.texture.DynamicTexture(width, height, zero);
    }

    public static void setNativePixelRgba(com.mojang.blaze3d.platform.NativeImage pixels, int x, int y, int r, int g, int b, int a) {
        pixels.setPixelRGBA(x, y, ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF));
    }

    public static int readTextureBlurClamp(net.minecraft.resources.ResourceLocation location) {
        try {
            var res = net.minecraft.client.Minecraft.getInstance().getResourceManager().getResource(location);
            if (res.isPresent()) {
                var sec = res.get().metadata().getSection(net.minecraft.client.resources.metadata.texture.TextureMetadataSection.SERIALIZER);
                if (sec.isPresent()) {
                    return (sec.get().isBlur() ? 1 : 0) | (sec.get().isClamp() ? 2 : 0);
                }
            }
        } catch (Exception ignored) { }
        return 0;
    }

    public static @Nullable AutoCloseable decodeTexture(net.minecraft.server.packs.resources.ResourceManager resources,
                                                        net.minecraft.resources.ResourceLocation location) {
        try {
            var res = resources.getResource(location).orElse(null);
            if (res == null) return null;
            try (var in = res.open()) {
                return com.mojang.blaze3d.platform.NativeImage.read(in);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void uploadDecodedTexture(net.minecraft.client.renderer.texture.TextureManager textureManager,
                                            net.minecraft.resources.ResourceLocation location, AutoCloseable decoded) {
        if (!(decoded instanceof com.mojang.blaze3d.platform.NativeImage img)) return;
        var texture = new net.minecraft.client.renderer.texture.DynamicTexture(img);
        textureManager.register(location, texture);
    }

    public static int minSection(net.minecraft.world.level.Level level) { return level.getMinSection(); }
    public static int maxSectionExclusive(net.minecraft.world.level.Level level) { return level.getMaxSection(); }
    public static int maxSectionInclusive(net.minecraft.world.level.Level level) { return level.getMaxSection() - 1; }

    public static net.minecraft.sounds.@Nullable SoundEvent soundEvent(net.minecraft.resources.ResourceLocation id) {
        return net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.get(id);
    }

    public static com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView lightmapTextureView() {
        return com.kltyton.lumenfx.gpu.LumenGpu.mcTextureView(
                net.minecraft.client.Minecraft.getInstance().gameRenderer.lightTexture().lightTexture);
    }

    public static long getLongOr(CompoundTag tag, String key, long fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getLong(key) : fallback;
    }
    public static java.util.Optional<CompoundTag> getCompoundOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_COMPOUND) ? java.util.Optional.of(tag.getCompound(key)) : java.util.Optional.empty();
    }
    public static java.util.Optional<ListTag> getListOptional(CompoundTag tag, String key) {
        Tag raw = tag.get(key);
        return raw instanceof ListTag list ? java.util.Optional.of(list) : java.util.Optional.empty();
    }
    public static java.util.Optional<java.util.UUID> readUuid(CompoundTag tag, String key) {
        if (!tag.contains(key)) return java.util.Optional.empty();
        if (tag.hasUUID(key)) return java.util.Optional.of(tag.getUUID(key));
        if (tag.contains(key, Tag.TAG_STRING)) {
            try { return java.util.Optional.of(java.util.UUID.fromString(tag.getString(key))); }
            catch (IllegalArgumentException ignored) { return java.util.Optional.empty(); }
        }
        return java.util.Optional.empty();
    }
    public static void storeUuid(CompoundTag tag, String key, java.util.UUID uuid) {
        tag.putUUID(key, uuid);
    }
    public static int numericIntValue(net.minecraft.nbt.NumericTag tag) { return tag.getAsInt(); }
    public static byte numericByteValue(net.minecraft.nbt.NumericTag tag) { return tag.getAsByte(); }
    public static short numericShortValue(net.minecraft.nbt.NumericTag tag) { return tag.getAsShort(); }
    public static long numericLongValue(net.minecraft.nbt.NumericTag tag) { return tag.getAsLong(); }
    public static float numericFloatValue(net.minecraft.nbt.NumericTag tag) { return tag.getAsFloat(); }
    public static double numericDoubleValue(net.minecraft.nbt.NumericTag tag) { return tag.getAsDouble(); }
    public static String tagAsString(net.minecraft.nbt.Tag tag) { return tag instanceof StringTag st ? st.getAsString() : ""; }
    public static java.util.Optional<String> getStringOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_STRING) ? java.util.Optional.of(tag.getString(key)) : java.util.Optional.empty();
    }
    public static java.util.Optional<Integer> getIntOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? java.util.Optional.of(tag.getInt(key)) : java.util.Optional.empty();
    }
    public static java.util.Optional<Float> getFloatOptional(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? java.util.Optional.of(tag.getFloat(key)) : java.util.Optional.empty();
    }
    public static ListTag listListOrEmpty(ListTag list, int index) {
        return index >= 0 && index < list.size() && list.get(index) instanceof ListTag inner ? inner : new ListTag();
    }

    public static void setNativePixelArgb(com.mojang.blaze3d.platform.NativeImage pixels, int x, int y, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        pixels.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
    }
    public static void setNativePixelAbgr(com.mojang.blaze3d.platform.NativeImage pixels, int x, int y, int abgr) {
        pixels.setPixelRGBA(x, y, abgr);
    }
    public static net.minecraft.client.renderer.texture.DynamicTexture newDynamicTexture(String label, com.mojang.blaze3d.platform.NativeImage image) {
        return new net.minecraft.client.renderer.texture.DynamicTexture(image);
    }
    public static net.minecraft.world.phys.shapes.VoxelShape occlusionShape(net.minecraft.world.level.block.state.BlockState state) {
        return state.getOcclusionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
    }

    public static int chunkX(net.minecraft.world.level.ChunkPos pos) { return pos.x; }
    public static int chunkZ(net.minecraft.world.level.ChunkPos pos) { return pos.z; }
    public static int chunkMinY(ChunkAccess chunk) { return chunk.getMinBuildHeight(); }
    public static int chunkMaxY(ChunkAccess chunk) { return chunk.getMaxBuildHeight() - 1; }
    public static java.util.concurrent.Executor backgroundExecutor(String name) { return net.minecraft.Util.backgroundExecutor(); }
    public static java.util.concurrent.Executor ioPool(String name) { return net.minecraft.Util.ioPool(); }
    public static boolean playSound(net.minecraft.client.sounds.SoundManager manager, net.minecraft.client.resources.sounds.SoundInstance voice) {
        manager.play(voice);
        return true;
    }
    public static net.minecraft.resources.ResourceLocation soundInstanceId(net.minecraft.client.resources.sounds.SoundInstance sound) { return sound.getLocation(); }
    public static net.minecraft.resources.ResourceLocation soundEventLocation(net.minecraft.sounds.SoundEvent event) { return event.getLocation(); }
    public static float cameraYRot(net.minecraft.client.Camera c) { return c.getYRot(); }
    public static org.joml.Quaternionf cameraRotation(net.minecraft.client.Camera c) { return c.rotation(); }
    public static net.minecraft.world.phys.Vec3 cameraPosition(net.minecraft.client.Camera c) { return c.getPosition(); }
    public static float cameraFov(net.minecraft.client.Camera c) { return 70.0f; }
    public static boolean canBeCollidedWith(Entity entity) { return entity.canBeCollidedWith(); }
    public static net.minecraft.core.Direction nearestDirection(net.minecraft.world.phys.Vec3 vec) { return net.minecraft.core.Direction.getNearest(vec.x, vec.y, vec.z); }
    public static float partialTick(net.minecraft.client.Minecraft mc) { return mc.getTimer().getGameTimeDeltaPartialTick(false); }
    public static boolean attachSoftCallbackBuffer(int buffer, int audioFormat, int sampleRate, long callback, long handle) {
        if (!org.lwjgl.openal.AL.getCapabilities().AL_SOFT_callback_buffer) return false;
        org.lwjgl.openal.SOFTCallbackBuffer.nalBufferCallbackSOFT(buffer, audioFormat, sampleRate, callback, handle);
        return true;
    }
    public static java.util.concurrent.Executor nonCriticalIoPool() { return net.minecraft.Util.nonCriticalIoPool(); }
    public static net.minecraft.client.sounds.FiniteAudioStream openOggStream(java.io.InputStream in) throws java.io.IOException {
        return new net.minecraft.client.sounds.JOrbisAudioStream(in);
    }
    public static float tickRate(net.minecraft.world.level.Level level) { return level.tickRateManager().tickrate(); }
    public static net.minecraft.client.resources.sounds.Sound createSound(
            net.minecraft.resources.ResourceLocation id, net.minecraft.util.valueproviders.SampledFloat volume,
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
