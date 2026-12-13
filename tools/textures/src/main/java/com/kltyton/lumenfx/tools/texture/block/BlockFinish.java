package com.kltyton.lumenfx.tools.texture.block;

/** Conservative LabPBR 1.3 material defaults. Values are data, not sRGB colours. */
enum BlockFinish {
    STONE(43, 10, 25, 13), POLISHED(118, 11, 12, 6), BRICK(58, 10, 23, 17),
    EARTH(26, 8, 52, 14), SAND(32, 8, 64, 8), WOOD(64, 10, 12, 12),
    BARK(36, 9, 21, 17), FIBRE(30, 8, 38, 7), PLANT(57, 9, 121, 6),
    GLASS(226, 10, 0, 0), ICE(185, 7, 84, 4), CRYSTAL(180, 14, 0, 12),
    WATER(239, 5, 0, 0), GEL(189, 7, 133, 4), LAVA(42, 10, 0, 4),
    IRON(162, 230, 0, 7), GOLD(189, 231, 0, 5), COPPER(157, 234, 0, 8),
    PATINA(83, 12, 14, 11), DARK_METAL(132, 255, 0, 9), CERAMIC(93, 10, 9, 6),
    SNOW(55, 6, 94, 6), LIGHT(142, 10, 0, 5), OBSIDIAN(148, 13, 0, 12);

    final int smoothness;
    final int reflectance;
    final int porosity;
    final int relief;

    BlockFinish(int smoothness, int reflectance, int porosity, int relief) {
        this.smoothness = smoothness;
        this.reflectance = reflectance;
        this.porosity = porosity;
        this.relief = relief;
    }

    static BlockFinish base(String key) {
        if (key.contains("_ore") || key.contains("gilded_blackstone")) return STONE;
        if (key.equals("block/ice") || has(key, "_ice", "ice_")) return ICE;
        if (has(key, "glass", "tinted_glass")) return GLASS;
        if (key.startsWith("block/water_") || key.contains("bubble_column")) return WATER;
        if (has(key, "/fire_", "/soul_fire_", "lava_", "magma", "nether_portal")) return LAVA;
        if (has(key, "slime", "honey_block")) return GEL;
        if (has(key, "amethyst", "diamond_block", "emerald_block", "quartz_block", "resin_block")) return CRYSTAL;
        if (key.contains("copper")) return has(key, "oxidized", "weathered") ? PATINA : COPPER;
        if (has(key, "gold_block", "raw_gold", "bell/", "bell_body")) return GOLD;
        if (has(key, "iron_", "raw_iron", "anvil", "chain", "heavy_core", "hopper", "cauldron", "/lantern", "/soul_lantern")) return IRON;
        if (has(key, "netherite", "ancient_debris")) return DARK_METAL;
        if (has(key, "obsidian", "respawn_anchor")) return OBSIDIAN;
        if (has(key, "glowstone", "shroomlight", "froglight", "sea_lantern", "redstone_lamp_on", "end_rod")) return LIGHT;
        if (has(key, "wool", "carpet", "bed/", "banner", "scaffolding_top", "moss_carpet")) return FIBRE;
        if (has(key, "snow", "powder_snow")) return SNOW;
        if (has(key, "leaves", "grass", "azalea", "petals", "flower", "moss", "vine", "sprout",
                "fern", "lichen", "bush", "sapling", "wheat", "kelp", "cactus", "sugar_cane", "lily",
                "tulip", "orchid", "allium", "poppy", "roots", "fungus", "daisy", "potted_", "dripleaf")) return PLANT;
        if (has(key, "planks", "stripped_", "_door", "trapdoor", "signs/", "chest/", "barrel", "bookshelf",
                "crafting_table", "bamboo", "ladder", "lectern", "jukebox", "note_block", "chiseled_bookshelf")) return WOOD;
        if (has(key, "_log", "_stem", "hyphae", "bark")) return BARK;
        if (has(key, "sandstone", "tuff", "basalt", "deepslate", "andesite", "granite", "diorite")
                && !has(key, "polished", "tile", "brick", "smooth")) return STONE;
        if (has(key, "brick", "tile", "mud_brick")) return BRICK;
        if (has(key, "terracotta", "decorated_pot", "flower_pot", "porcelain", "clay")) return CERAMIC;
        if (has(key, "sand", "gravel", "concrete_powder")) return SAND;
        if (has(key, "podzol", "mud", "dirt", "soil", "farmland", "mycelium", "composter")) return EARTH;
        if (has(key, "polished", "smooth", "glazed", "calcite", "prismarine", "concrete")) return POLISHED;
        return STONE;
    }

    /** Keep oxidation and stone matrix dielectric, even inside an otherwise reflective sprite. */
    BlockFinish forTexel(String key, int red, int green, int blue) {
        if (this == COPPER || this == PATINA) {
            if (green > red + 7 && blue > red + 2) return PATINA;
            if (red > green + 17 && red > blue + 22) return COPPER;
        }
        if (key.contains("_ore") || key.contains("gilded_blackstone")) {
            if (key.contains("gold") && red > blue + 47 && green > blue + 27) return GOLD;
            if (key.contains("iron") && red > blue + 19 && red > 110) return IRON;
            if (key.contains("copper") && red > green + 27 && red > blue + 36) return COPPER;
            if (green > red + 40 && blue > red + 8) return key.contains("copper") ? PATINA : CRYSTAL;
        }
        if (key.contains("rail") && Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue)) < 12) return IRON;
        if (key.contains("rail") && red > blue + 50 && green > blue + 46) return GOLD;
        if (key.contains("lantern") && (red > 194 && green > 110 || green > 170 && blue > 145)) return LIGHT;
        return this;
    }

    private static boolean has(String key, String... fragments) {
        for (String fragment : fragments) if (key.contains(fragment)) return true;
        return false;
    }
}
