package dev.stemcraft.service.rules;

import com.google.gson.Gson;
import dev.stemcraft.api.service.editor.WebViewField;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared adapter from a domain's block catalogue and program to the browser workspace. */
final class RuleWorkspace {
    private static final Gson JSON = new Gson();
    private RuleWorkspace() { }

    static WebViewField field(String name, Object program, List<Map<String, Object>> catalogue,
                              Map<String, Object> options) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("$catalogue", JSON.toJson(catalogue));
        if (catalogue.stream().anyMatch(block -> "effect".equals(block.get("id")) || "give-effect".equals(block.get("id"))))
            attrs.put("$effect-choices", JSON.toJson(RuleEffectNames.choices()));
        if (catalogue.stream().anyMatch(block -> "spawn-mob".equals(block.get("id"))))
            attrs.put("$vanilla-mob-choices", JSON.toJson(RuleMobSpawns.TYPES));
        if (catalogue.stream().anyMatch(block -> RuleMobSpawns.CUSTOM.equals(block.get("id"))))
            attrs.put("$custom-mob-choices", JSON.toJson(RuleMobSpawns.customChoices()));
        options.forEach((key,value) -> attrs.put("$" + key, value instanceof String text ? text : JSON.toJson(value)));
        return new WebViewField("rule-list", name, "ScriptBlocks", JSON.toJson(program),
            "", false, null, List.of(), attrs, true);
    }
}
