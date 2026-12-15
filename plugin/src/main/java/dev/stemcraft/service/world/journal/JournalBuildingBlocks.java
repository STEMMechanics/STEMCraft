package dev.stemcraft.service.world.journal;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Canonical building blocks without tile data, connections, gravity or neighbour-dependent properties. */
final class JournalBuildingBlocks {
    static final Set<String> STATES = states();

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
            "netherite_block", "amethyst_block", "snow_block", "glowstone", "crying_obsidian",
            "bamboo_mosaic", "bookshelf", "chiseled_stone_bricks", "cracked_stone_bricks", "chiseled_quartz_block",
            "chiseled_sandstone", "chiseled_red_sandstone", "chiseled_nether_bricks", "cracked_nether_bricks",
            "chiseled_deepslate", "cracked_deepslate_bricks", "cracked_deepslate_tiles", "chiseled_polished_blackstone",
            "cracked_polished_blackstone_bricks", "gilded_blackstone", "tuff", "chiseled_tuff", "polished_tuff",
            "tuff_bricks", "chiseled_tuff_bricks", "smooth_basalt", "calcite", "dripstone_block",
            "coarse_dirt", "rooted_dirt", "clay", "moss_block", "pale_moss_block", "soul_soil", "netherrack",
            "nether_wart_block", "warped_wart_block", "shroomlight", "ancient_debris", "nether_quartz_ore",
            "nether_gold_ore", "resin_block", "resin_bricks", "chiseled_resin_bricks", "packed_ice", "blue_ice",
            "melon", "pumpkin", "honeycomb_block"))
            states.add("minecraft:" + block);
        for (String colour : List.of("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black")) {
            for (String face : List.of("north","east","south","west"))
                states.add("minecraft:"+colour+"_glazed_terracotta[facing="+face+"]");
            for (String family : List.of("wool", "concrete", "terracotta", "stained_glass"))
                states.add("minecraft:" + colour + "_" + family);
        }
        for (String metal : List.of("iron","gold","copper")) states.add("minecraft:raw_"+metal+"_block");
        for (String ore : List.of("iron","gold","copper","diamond","emerald","coal","lapis")) {
            states.add("minecraft:"+ore+"_ore");
            states.add("minecraft:deepslate_"+ore+"_ore");
        }
        for (String wax : List.of("", "waxed_")) for (String stage : List.of("", "exposed_", "weathered_", "oxidized_")) {
            String prefix=wax+stage;
            states.add("minecraft:"+prefix+(stage.isEmpty() ? "copper_block" : "copper"));
            states.add("minecraft:"+prefix+"cut_copper");
            states.add("minecraft:"+prefix+"chiseled_copper");
            addSlabs(states,prefix+"cut_copper");
        }
        for (String base : List.of("stone","smooth_stone","sandstone","cut_sandstone","smooth_sandstone",
            "red_sandstone","cut_red_sandstone","smooth_red_sandstone","cobblestone","mossy_cobblestone",
            "brick","stone_brick","mossy_stone_brick","nether_brick","red_nether_brick","quartz","smooth_quartz",
            "purpur","prismarine","prismarine_brick","dark_prismarine","granite","diorite","andesite",
            "polished_granite","polished_diorite","polished_andesite","blackstone","polished_blackstone",
            "polished_blackstone_brick","cobbled_deepslate","polished_deepslate","deepslate_brick","deepslate_tile",
            "tuff","polished_tuff","tuff_brick","mud_brick","resin_brick","bamboo_mosaic")) addSlabs(states,base);
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove",
            "cherry", "pale_oak", "crimson", "warped", "bamboo")) {
            addSlabs(states,wood);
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
        for (String pillar : List.of("quartz_pillar", "purpur_pillar", "deepslate", "bone_block", "hay_block", "basalt", "polished_basalt"))
            addAxes(states, pillar);
        return Set.copyOf(states);
    }

    private static void addSlabs(Set<String> states,String base) {
        for (String type : List.of("top","bottom","double"))
            states.add("minecraft:"+base+"_slab[type="+type+",waterlogged=false]");
    }

    private static void addAxes(Set<String> states, String name) {
        for (String axis : List.of("x", "y", "z"))
            states.add("minecraft:" + name + "[axis=" + axis + "]");
    }
}
