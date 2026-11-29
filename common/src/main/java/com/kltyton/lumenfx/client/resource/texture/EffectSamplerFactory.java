package com.kltyton.lumenfx.client.resource.texture;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import java.util.OptionalDouble;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL44C;

/** Source sampler settings share native creation and deferred destruction across OpenGL and Vulkan. */
public final class EffectSamplerFactory {
    public record Settings(TextureMetadata.Address addressX, TextureMetadata.Address addressY,
                           TextureMetadata.FilterMode minMag, TextureMetadata.FilterMode mip, int maxAnisotropy) {
        public Settings {
            if (addressX == null || addressY == null || minMag == null || mip == null || mip == TextureMetadata.FilterMode.ANISO || maxAnisotropy < 1)
                throw new IllegalArgumentException("Invalid source texture sampler settings");
        }
    }

    public record SamplerCreation(Settings settings, TextureMetadata.Address addressZ, float lodBias) { }

    private static final ThreadLocal<SamplerCreation> SETTINGS = new ThreadLocal<>();

    private EffectSamplerFactory() { }

    public static SamplerCreation activeCreation() {
        return SETTINGS.get();
    }

    public static Settings read(com.google.gson.JsonObject data) {
        return new Settings(TextureMetadata.Address.valueOf(data.get("address_x").getAsString().toUpperCase(java.util.Locale.ROOT)),
                TextureMetadata.Address.valueOf(data.get("address_y").getAsString().toUpperCase(java.util.Locale.ROOT)),
                TextureMetadata.FilterMode.valueOf(data.get("min_mag_filter").getAsString().toUpperCase(java.util.Locale.ROOT)),
                TextureMetadata.FilterMode.valueOf(data.get("mip_filter").getAsString().toUpperCase(java.util.Locale.ROOT)),
                data.get("max_anisotropy").getAsInt());
    }

    static LumenGpuSampler create(TextureMetadata metadata, int mipLevels) {
        return create(new Settings(metadata.addressX(), metadata.addressY(), metadata.minMag(), metadata.mip(), metadata.maxAnisotropy()), mipLevels);
    }

    public static LumenGpuSampler create(Settings metadata, int mipLevels) {
        return create(metadata, TextureMetadata.Address.WRAP, mipLevels, 0.0f);
    }

    public static LumenGpuSampler create(Settings metadata, TextureMetadata.Address addressZ, int mipLevels, float lodBias) {
        if (mipLevels < 1) throw new IllegalArgumentException("Sampler requires at least one mip");
        if (addressZ == null || !Float.isFinite(lodBias)) throw new IllegalArgumentException("Invalid sampler W address or LOD bias");
        LumenFilterMode filter = metadata.minMag() == TextureMetadata.FilterMode.POINT ? LumenFilterMode.NEAREST : LumenFilterMode.LINEAR;
        LumenGpuDevice device = LumenGpu.getDevice();
        int supported = device.getDeviceInfo().limits().maxAnisotropy();
        int anisotropy = metadata.minMag() == TextureMetadata.FilterMode.ANISO ? Math.min(metadata.maxAnisotropy(), supported) : 1;
        float supportedLodBias = lodBias == 0 ? 0 : supportedLodBias(device);
        float boundedLodBias = com.kltyton.lumenfx.compat.LumenMath.clamp(lodBias, -supportedLodBias, supportedLodBias);
        var creation = new SamplerCreation(metadata, addressZ, boundedLodBias);
        SamplerCreation previous = SETTINGS.get();
        LumenGpuSampler sampler;
        SETTINGS.set(creation);
        try {
            sampler = device.createSampler(address(metadata.addressX()), address(metadata.addressY()),
                    filter, filter, anisotropy, OptionalDouble.of(mipLevels - 1));
        } finally {
            if (previous == null) SETTINGS.remove(); else SETTINGS.set(previous);
        }
        if (device.isOpenGl()) {
            int glId = sampler.glHandle();
            boolean point = metadata.mip() == TextureMetadata.FilterMode.POINT;
            int minFilter = filter == LumenFilterMode.NEAREST
                    ? point ? GL33C.GL_NEAREST_MIPMAP_NEAREST : GL33C.GL_NEAREST_MIPMAP_LINEAR
                    : point ? GL33C.GL_LINEAR_MIPMAP_NEAREST : GL33C.GL_LINEAR_MIPMAP_LINEAR;
            GL33C.glSamplerParameteri(glId, GL33C.GL_TEXTURE_MIN_FILTER, minFilter);
            GL33C.glSamplerParameteri(glId, GL12C.GL_TEXTURE_WRAP_R, glAddress(addressZ));
            GL33C.glSamplerParameterf(glId, GL14C.GL_TEXTURE_LOD_BIAS, boundedLodBias);
            if (metadata.addressX() == TextureMetadata.Address.MIRROR || metadata.addressX() == TextureMetadata.Address.MIRROR_ONCE)
                GL33C.glSamplerParameteri(glId, GL33C.GL_TEXTURE_WRAP_S, glAddress(metadata.addressX()));
            if (metadata.addressY() == TextureMetadata.Address.MIRROR || metadata.addressY() == TextureMetadata.Address.MIRROR_ONCE)
                GL33C.glSamplerParameteri(glId, GL33C.GL_TEXTURE_WRAP_T, glAddress(metadata.addressY()));
        } else if (!device.isVulkan()) {
            sampler.close();
            throw new IllegalStateException("Unsupported effect sampler backend " + sampler.getClass().getName());
        }
        return sampler;
    }

    /** Constructor hook is confined to this thread's effect sampler creation. */
    public static int vulkanMipmapMode(int original) {
        SamplerCreation creation = SETTINGS.get();
        return creation == null ? original : creation.settings().mip() == TextureMetadata.FilterMode.POINT ? 0 : 1;
    }

    public static int vulkanAddressMode(int original, boolean vertical) {
        SamplerCreation creation = SETTINGS.get();
        if (creation == null) return original;
        TextureMetadata.Address address = vertical ? creation.settings().addressY() : creation.settings().addressX();
        return switch (address) {
            case MIRROR -> 1; // VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT
            case MIRROR_ONCE -> 4; // VK_SAMPLER_ADDRESS_MODE_MIRROR_CLAMP_TO_EDGE
            default -> original;
        };
    }

    public static float vulkanLodBias(float original) {
        SamplerCreation creation = SETTINGS.get();
        return creation == null ? original : creation.lodBias();
    }

    private static float supportedLodBias(LumenGpuDevice device) {
        if (device.isOpenGl()) {
            return Math.max(0.0f, GL33C.glGetFloat(GL14C.GL_MAX_TEXTURE_LOD_BIAS));
        }
        LumenVulkanBridge vk = LumenVulkanBridge.get();
        if (vk != null && device.isVulkan()) {
            return vk.supportedSamplerLodBias(device);
        }
        throw new IllegalStateException("Unsupported sampler backend " + device.getClass().getName());
    }

    private static int glAddress(TextureMetadata.Address address) {
        return switch (address) {
            case WRAP -> GL11C.GL_REPEAT;
            case CLAMP -> GL12C.GL_CLAMP_TO_EDGE;
            case MIRROR -> GL33C.GL_MIRRORED_REPEAT;
            case MIRROR_ONCE -> GL44C.GL_MIRROR_CLAMP_TO_EDGE;
        };
    }

    private static LumenAddressMode address(TextureMetadata.Address address) {
        return address == TextureMetadata.Address.CLAMP ? LumenAddressMode.CLAMP_TO_EDGE : LumenAddressMode.REPEAT;
    }
}
