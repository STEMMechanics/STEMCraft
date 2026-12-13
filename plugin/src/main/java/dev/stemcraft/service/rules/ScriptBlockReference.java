package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptHat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Blank palettes only. Never reads player, world, NPC or content-pack records. */
public final class ScriptBlockReference {
    private ScriptBlockReference() { }

    public static Map<String, WebViewField> itemAndMobProfiles(ScriptBlocks scripts) {
        Map<String, WebViewField> profiles = new LinkedHashMap<>();
        profiles.put("Custom item use & holding", ItemUseScriptEditor.editor(null, null, "reference", scripts));
        profiles.put("Food", ConsumableScriptBlocks.editor(null, "eats this item"));
        profiles.put("Potions", ConsumableScriptBlocks.editor(null, "drinks this item"));
        for (AttachedScripts.Profile profile : AttachedScripts.Profile.values()) {
            String title = switch (profile) {
                case SWORD -> "Swords";
                case ARMOUR -> "Armour";
                case SHIELD -> "Shields";
                case MOB -> "Custom mobs";
            };
            profiles.put(title, AttachedScripts.editor("reference", null, profile));
        }
        return profiles;
    }

    /** Reference for the bundled Citizens bridge. Actions are sourced from the installed registry. */
    public static WebViewField citizens(ScriptBlocks scripts) {
        String kind = "citizens:npc";
        var context = new ScriptContext(kind, "reference", Set.of("player", "npc", "reply"));
        var hats = List.of(
            new ScriptHat("citizens:right-click", "When {player} right-clicks {npc}", "", "NPC_CLICK",
                Map.of("player", "player", "npc", "npc"), Set.of(kind)),
            new ScriptHat("citizens:answer", "When {player} answers", "", "NPC_ANSWER",
                Map.of("player", "player", "npc", "npc", "reply", "reply"), Set.of(kind)),
            new ScriptHat("citizens:choice", "When {player} chooses", "", "NPC_CHOICE",
                Map.of("player", "player", "npc", "npc", "reply", "reply"), Set.of(kind)));
        if (hats.stream().noneMatch(hat -> !scripts.actions(context, hat.id()).isEmpty())) return null;
        var catalogue = new ArrayList<>(scripts.eventCatalogue(context, "NPC_SCRIPT", hats));
        for (var descriptor : scripts.sharedCatalogue("NPC_CLICK")) {
            var copy = new LinkedHashMap<>(descriptor);
            if (copy.get("contexts") instanceof List<?> contexts && contexts.contains("NPC_CLICK"))
                copy.put("contexts", hats.stream().map(ScriptHat::bodyContext).toList());
            catalogue.add(copy);
        }
        return scripts.workspace("reference", List.of(), catalogue, Map.of(
            "root-type", "citizens:npc-events", "root-context", "NPC_SCRIPT",
            "workspace-context", context, "reporters", scripts.sharedReporters()));
    }
}
