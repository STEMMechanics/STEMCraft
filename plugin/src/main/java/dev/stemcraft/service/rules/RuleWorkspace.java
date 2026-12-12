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
        options.forEach((key,value) -> attrs.put("$" + key, value instanceof String text ? text : JSON.toJson(value)));
        return new WebViewField("rule-list", name, "ScriptBlocks", JSON.toJson(program),
            "", false, null, List.of(), attrs, true);
    }
}
