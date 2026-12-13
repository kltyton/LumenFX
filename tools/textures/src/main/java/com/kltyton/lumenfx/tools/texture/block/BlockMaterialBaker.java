package com.kltyton.lumenfx.tools.texture.block;

import java.awt.image.BufferedImage;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/** Offline only. Emits LabPBR maps without copying any vanilla albedo into the pack. */
public final class BlockMaterialBaker {
    private static final String ROOT = "assets/minecraft/textures/";
    private static final List<String> BLOCK_ENTITIES = List.of("bell/", "chest/", "bed/", "signs/",
            "conduit/", "decorated_pot/", "banner/", "banner_base.", "enchantment/enchanting_table_book.",
            "enchanting_table_book.", "shulker/shulker");

    private BlockMaterialBaker() {}

    public static void main(String[] args) throws IOException {
        Path target = Path.of(args[1]);
        Files.createDirectories(target.getParent());
        ImageIO.setUseCache(false);
        try (var jar = new ZipFile(args[0]);
             var zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(target)))) {
            var names = jar.stream().map(ZipEntry::getName).filter(BlockMaterialBaker::isSurface).sorted().toList();
            if (names.isEmpty()) throw new IOException("No block textures in " + args[0]);
            int blocks = 0;
            for (String path : names) {
                String key = path.substring(ROOT.length(), path.length() - 4);
                if (key.startsWith("block/")) blocks++;
                try (var input = jar.getInputStream(jar.getEntry(path))) {
                    BufferedImage image = ImageIO.read(input);
                    if (image == null) throw new IOException("Unreadable texture " + path);
                    boolean animation = jar.getEntry(path + ".mcmeta") != null && image.getHeight() > image.getWidth();
                    bake(key, image, animation, zip);
                }
            }
            System.out.printf("LabPBR: %d block sprites, %d block entity surfaces, %d maps%n",
                    blocks, names.size() - blocks, names.size() * 2);
        }
    }

    private static boolean isSurface(String path) {
        if (!path.startsWith(ROOT) || !path.endsWith(".png") || path.endsWith("_n.png") || path.endsWith("_s.png")) return false;
        if (path.startsWith(ROOT + "block/")) return true;
        return path.startsWith(ROOT + "entity/") && BLOCK_ENTITIES.stream().anyMatch(p -> path.startsWith(ROOT + "entity/" + p));
    }

    private static void bake(String key, BufferedImage src, boolean animated, ZipOutputStream out) throws IOException {
        BlockFinish base = BlockFinish.base(key);
        int w = src.getWidth(), h = src.getHeight();
        int frame = animated ? w : h;
        if (h % frame != 0) throw new IOException("Invalid frame grid for " + key);
        BufferedImage normal = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        BufferedImage specular = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        double[] luminance = new double[w * frame];
        for (int origin = 0; origin < h; origin += frame) {
            int samples = 0;
            double total = 0;
            for (int k = 0; k < luminance.length; k++) {
                int px = src.getRGB(k % w, origin + k / w);
                if (px >>> 24 == 0) {
                    luminance[k] = -1;
                    continue;
                }
                luminance[k] = (54 * (px >> 16 & 255) + 183 * (px >> 8 & 255) + 19 * (px & 255)) / 65280.0;
                total += luminance[k];
                samples++;
            }
            double mean = total / Math.max(1, samples);
            for (int i = 0; i < luminance.length; i++) {
                int x = i % w, y = i / w;
                double value = luminance[i];
                if (value < 0) {
                    normal.setRGB(x, origin + y, 0xff8080ff);
                    specular.setRGB(x, origin + y, 0xff000000);
                    continue;
                }
                int pixel = src.getRGB(x, origin + y);
                var finish = base.forTexel(key, pixel >> 16 & 255, pixel >> 8 & 255, pixel & 255);
                double left = sample(luminance, y * w + (x + w - 1) % w, value);
                double right = sample(luminance, y * w + (x + 1) % w, value);
                double top = sample(luminance, (y + frame - 1) % frame * w + x, value);
                double bottom = sample(luminance, (y + 1) % frame * w + x, value);
                double dx = (left - right) * finish.relief * .10;
                double dy = (top - bottom) * finish.relief * .10;
                double scale = 127 / Math.sqrt(1 + dx * dx + dy * dy);
                double cavity = Math.max(0, (left + right + top + bottom) * .25 - value);
                double relief = finish.relief * Math.max(0, .42 + mean - value);
                int ao = u8(255 - Math.min(31, cavity * finish.relief * 6));
                normal.setRGB(x, origin + y, rgba(u8(127.5 + dx * scale), u8(127.5 + dy * scale), ao, u8(255 - relief)));
                int gloss = u8(finish.smoothness + (value - mean) * Math.min(finish.relief * 2, 22) - cavity * 12);
                // 255 is the LabPBR non-emissive sentinel. Let vanilla and shaders own emission.
                specular.setRGB(x, origin + y, rgba(gloss, finish.reflectance, finish.porosity, 255));
            }
        }
        write(out, ROOT + key + "_n.png", normal);
        write(out, ROOT + key + "_s.png", specular);
    }

    private static double sample(double[] pixels, int i, double here) { return pixels[i] < 0 ? here : pixels[i]; }
    private static int u8(double d) { return (int) Math.max(0, Math.min(255, Math.round(d))); }
    private static int rgba(int r, int g, int b, int a) { return a << 24 | r << 16 | g << 8 | b; }

    private static void write(ZipOutputStream zip, String name, BufferedImage data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        zip.putNextEntry(entry);
        if (!ImageIO.write(data, "png", zip)) throw new IOException("No PNG encoder for " + name);
        zip.closeEntry();
    }
}
