package com.kltyton.lumenfx.client.render.diagnostic;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.math.HalfFloat;
import com.mojang.logging.LogUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Asynchronous probes of the actual compositing inputs. Coordinates start at the top left. */
public final class PixelTrace {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final List<Point> POINTS = configuredPoints();
    public static final boolean ENABLED = !POINTS.isEmpty();
    public static final boolean TRACE_SPRITES = ENABLED
            && Boolean.parseBoolean(System.getProperty("lumenfx.profile.pixelSprites", "true"));
    private static final List<String> BATCH_FILTER = java.util.Arrays.stream(
            System.getProperty("lumenfx.profile.pixelBatches", "").split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toList();
    public static final boolean TRACE_BATCHES = ENABLED && !BATCH_FILTER.isEmpty();
    private static long frame;
    private static boolean matched, depthQueued;
    private static int composition, batchNumber;
    private static float[] depthTransform;

    private PixelTrace() { }

    public record Point(int x, int y) {
        // Screenshot writes texture row r to image row height-1-r on both Vulkan and GL.
        // The copy API takes raw texels, independently of the clip-space convention.
        public int textureY(int height) {
            if (y < 0 || y >= height) throw new IllegalArgumentException("Pixel outside height " + height);
            return height - 1 - y;
        }
    }

    private static List<Point> configuredPoints() {
        if (!MaterialTrace.ENABLED) return List.of();
        try {
            return points(System.getProperty("lumenfx.profile.pixels", ""));
        } catch (IllegalArgumentException error) {
            LOGGER.warn("Invalid lumenfx.profile.pixels, expected x,y;x,y. No pixels selected.", error);
            return List.of();
        }
    }

    public static List<Point> points(String coordinates) {
        if (coordinates.isBlank()) return List.of();
        var result = new ArrayList<Point>();
        for (String token : coordinates.split(";", -1)) {
            String[] pair = token.split(",", -1);
            if (pair.length != 2) throw new IllegalArgumentException("Expected pixel x,y: " + token);
            var point = new Point(Integer.parseInt(pair[0].trim()), Integer.parseInt(pair[1].trim()));
            if (point.x < 0 || point.y < 0) throw new IllegalArgumentException("Negative pixel coordinate: " + token);
            if (!result.contains(point)) result.add(point);
        }
        return List.copyOf(result);
    }

    public static void beginFrame(long sequence) {
        frame = sequence;
        matched = depthQueued = false;
        composition = batchNumber = 0;
        depthTransform = null;
    }

    public static void depthTransform(float[] transform) { depthTransform = transform; }

    public static void markDraw() { matched = true; }

    /** Only the final component is accepted, so material_1 cannot match material_15. */
    public static boolean selectsBatch(Object shader) {
        if (!TRACE_BATCHES || !MaterialTrace.matches(shader)) return false;
        String path = shader.toString();
        return BATCH_FILTER.contains(path.substring(path.lastIndexOf('/') + 1));
    }

    public static String beginBatch(Object shader, LumenGpuTexture layer) {
        String id = (++batchNumber) + ":" + shader;
        sample("batchBefore:" + id, layer);
        return id;
    }

    public static void endBatch(String id, LumenGpuTexture layer) {
        sample("batchAfter:" + id, layer);
    }

    public static void sceneDepth(LumenGpuTextureView view) {
        if (depthQueued || frame == 0) return;
        depthQueued = true;
        sample("sceneDepth", view.texture());
    }

    public static void beforeComposite(LumenGpuTexture background, LumenGpuTexture layer,
                                       @Nullable LumenGpuTexture modulation) {
        if (!matched) return;
        composition++;
        sample("background", background);
        sample("translucency", layer);
        if (modulation != null) sample("modulation", modulation);
    }

    public static void beforeLayers(LumenGpuTexture scene) {
        if (matched) sample("beforeLayers", scene);
    }

    public static void beforeEncode(LumenGpuTexture scene) {
        if (matched) sample("beforeEncode", scene);
    }

    public static void afterComposite(LumenGpuTexture hdr) {
        if (matched) sample("compositeHDR", hdr);
    }

    public static void encoded(LumenGpuTexture destination) {
        if (matched) sample("encoded", destination);
    }

    private static void sample(String stage, LumenGpuTexture image) {
        var format = image.getFormat();
        if ((image.usage() & LumenGpuTexture.USAGE_COPY_SRC) == 0 || !supported(format)) {
            LOGGER.warn("LumenFX pixel frame={} stage={} readback unavailable format={} usage={}",
                    frame, stage, format, image.usage());
            return;
        }
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        int width = image.getWidth(0), height = image.getHeight(0);
        long sequence = frame, at = System.nanoTime();
        int pass = composition;
        float[] transform = depthTransform;
        for (Point point : POINTS) {
            if (point.x >= width || point.y >= height) {
                LOGGER.warn("LumenFX pixel {} outside {}x{} for {}", point, width, height, stage);
                continue;
            }
            int y = point.textureY(height);
            var buffer = device.createBuffer(() -> "LumenFX pixel " + stage,
                    LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_MAP_READ, format.blockSize());
            try {
                encoder.copyTextureToBuffer(image, buffer, 0, () -> {
                    try (buffer; var mapped = buffer.slice().map(true, false)) {
                        float[] value = decode(format, mapped.data().order(ByteOrder.nativeOrder()));
                        if (format == LumenGpuFormat.D32_FLOAT && transform != null) {
                            float d = value[0];
                            float cm = d * transform[0] + transform[1] + 1f / (d * transform[2] - transform[3]);
                            LOGGER.info("LumenFX depth frame={} atNs={} xy={},{} sceneViewCm={} rawXY={},{}",
                                    sequence, at, point.x, point.y, cm, point.x, y);
                        }
                        LOGGER.info("LumenFX pixel frame={} atNs={} pass={} stage={} size={}x{} xy={},{} format={} value={} rawXY={},{}",
                                sequence, at, pass, stage, width, height, point.x, point.y, format, value, point.x, y);
                    }
                }, 0, point.x, y, 1, 1);
            } catch (RuntimeException | Error failure) {
                LumenGpu.queueFencedTask(() -> { if (!buffer.isClosed()) buffer.close(); });
                throw failure;
            }
        }
    }

    private static boolean supported(LumenGpuFormat format) {
        return switch (format) {
            case D32_FLOAT, R32_FLOAT, RGBA16_FLOAT, RGBA32_FLOAT, RGBA8_UNORM -> true;
            default -> false;
        };
    }

    public static float[] decode(LumenGpuFormat format, ByteBuffer data) {
        if (format == LumenGpuFormat.D32_FLOAT || format == LumenGpuFormat.R32_FLOAT)
            return new float[]{data.getFloat()};
        float[] rgba = new float[4];
        for (int i = 0; i < rgba.length; i++) {
            rgba[i] = switch (format) {
                case RGBA16_FLOAT -> HalfFloat.toFloat(data.getShort());
                case RGBA32_FLOAT -> data.getFloat();
                case RGBA8_UNORM -> Byte.toUnsignedInt(data.get()) / 255f;
                default -> throw new IllegalArgumentException("Unsupported pixel format " + format);
            };
        }
        return rgba;
    }
}
