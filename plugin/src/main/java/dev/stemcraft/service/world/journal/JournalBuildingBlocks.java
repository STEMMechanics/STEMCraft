package dev.stemcraft.service.world.journal;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Canonical full blocks without tile data, connections, gravity or neighbour-dependent properties. */
final class JournalBuildingBlocks {
    private static final Set<String> STATES = states();

    private JournalBuildingBlocks() {}

    static boolean supported(String data) {
        return data != null && STATES.contains(data);
    }

    private static Set<String> states() {
        var states = new HashSet<String>();
        for (String block : List.of("stone", "cobblestone", "deepslate", "cobbled_deepslate", "granite",
            "diorite", "andesite", "bricks", "stone_bricks", "deepslate_bricks", "obsidian", "glass", "dirt",
            "gold_block", "diamond_block", "quartz_block", "polished_andesite", "iron_block", "emerald_block",
            "prismarine_bricks", "sea_lantern", "terracotta", "polished_diorite", "polished_granite", "smooth_stone",
            "polished_deepslate", "deepslate_tiles", "blackstone", "polished_blackstone", "polished_blackstone_bricks",
            "prismarine", "dark_prismarine", "sandstone", "cut_sandstone", "smooth_sandstone", "red_sandstone",
            "cut_red_sandstone", "smooth_red_sandstone", "smooth_quartz", "quartz_bricks", "purpur_block",
            "nether_bricks", "red_nether_bricks", "end_stone", "end_stone_bricks", "mossy_stone_bricks",
            "mossy_cobblestone", "mud_bricks", "packed_mud", "tinted_glass", "coal_block", "lapis_block",
            "netherite_block", "amethyst_block", "snow_block", "glowstone", "crying_obsidian"))
            states.add("minecraft:" + block);
        for (String colour : List.of("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"))
            for (String family : List.of("wool", "concrete", "terracotta", "stained_glass"))
                states.add("minecraft:" + colour + "_" + family);
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove",
            "cherry", "pale_oak", "crimson", "warped", "bamboo")) {
            states.add("minecraft:" + wood + "_planks");
            var forms = switch (wood) {
                case "bamboo" -> List.of("block");
                case "crimson", "warped" -> List.of("stem", "hyphae");
                default -> List.of("log", "wood");
            };
            for (String form : forms) {
                addAxes(states, wood + "_" + form);
                addAxes(states, "stripped_" + wood + "_" + form);
            }
        }
        for (String pillar : List.of("quartz_pillar", "purpur_pillar", "deepslate", "bone_block", "hay_block"))
            addAxes(states, pillar);
        return Set.copyOf(states);
    }

    private static void addAxes(Set<String> states, String name) {
        for (String axis : List.of("x", "y", "z"))
            states.add("minecraft:" + name + "[axis=" + axis + "]");
    }
}
