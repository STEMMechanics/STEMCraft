package dev.stemcraft.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import dev.stemcraft.api.config.ConfigFile;

/** Workbench projection of canonical pack recipes and unsaved legacy inline entries. */
final class ItemRecipeEditor {
    record Source(File file, ConfigFile config, boolean writable) {}
    record Row(String key, String id, String mode, ItemCraftingRecipe pattern, boolean editable,
               Source source, Map<String,Object> original) {
        Map<String,Object> display() {
            var details = new LinkedHashMap<String,Object>(pattern == null ? Map.of("mode",mode) : pattern.values());
            details.put("key",key);
            details.put("title",id.replace('_',' ').replace('-',' '));
            details.put("editable",editable);
            return details;
        }
    }
    record Snapshot(String revision, List<Row> rows, List<Source> sources) {
        Map<String,Object> display() { return Map.of("revision", revision, "rows", rows.stream().map(Row::display).toList()); }
    }

    private ItemRecipeEditor() { }

    static Snapshot snapshot(List<Source> sources, Map<String,Object> item, String itemId, int limit,
                             Predicate<String> custom) {
        List<Row> rows = new ArrayList<>();
        var revision = new StringBuilder();
        for (Source source : sources) {
            var raw = ContentPackServiceImpl.configurationMap(source.config(), "recipes");
            for (String mode : List.of("shaped", "shapeless", "furnace", "smoker", "blast_furnace", "campfire",
                    "smithing_transform", "brewing")) {
                map(raw.get(mode)).forEach((id,value) -> {
                    var definition = map(value);
                    if (!matches(definition.get("result"),itemId)) return;
                    ItemCraftingRecipe pattern = decode(mode, definition, limit, custom);
                    String key = digest(source.file().getAbsolutePath() + "\n" + mode + "\n" + id);
                    rows.add(new Row(key,id,mode,pattern,source.writable() && pattern != null,source,definition));
                });
            }
            if (source.writable()) revision.append(source.file().getAbsolutePath()).append(':').append(fileRevision(source.file())).append('\n');
        }
        if (item.containsKey(ItemCraftingRecipe.FIELD)) {
            try {
                var pattern = ItemCraftingRecipe.parse(item.get(ItemCraftingRecipe.FIELD),limit,custom);
                if (pattern != null) rows.add(new Row("inline","Earlier web recipe",pattern.mode(),pattern,true,null,Map.of()));
            } catch (IllegalArgumentException ignored) {
                rows.add(new Row("inline","Earlier web recipe","custom recipe",null,false,null,Map.of()));
            }
        }
        return new Snapshot(digest(revision.toString()),List.copyOf(rows),List.copyOf(sources));
    }

    private static String fileRevision(File file) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath()))); }
        catch (IOException error) { throw new IllegalArgumentException("Could not read a recipe source file.", error); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static String digest(String data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    static boolean matches(Object result, String item) {
        if (!(result instanceof String text) || text.startsWith("minecraft:")) return false;
        String value = text.strip().toLowerCase(Locale.ROOT);
        if (value.startsWith("custom:")) value = value.substring(7);
        return local(value).equals(local(item));
    }

    private static String local(String id) { return id.substring(id.indexOf(':')+1).replace('_','-').toLowerCase(Locale.ROOT); }

    static ItemCraftingRecipe decode(String mode, Map<String,Object> def, int limit, Predicate<String> custom) {
        var grid = new ArrayList<>(Collections.nCopies(9,""));
        if ("shapeless".equals(mode)) {
            if (!(def.get("ingredients") instanceof List<?> ingredients) || ingredients.size() > 9) return null;
            for (int i=0;i<ingredients.size();i++) {
                if (!(ingredients.get(i) instanceof String text)) return null;
                grid.set(i,text);
            }
        } else if ("shaped".equals(mode)) {
            if (!(def.get("shape") instanceof List<?> shape) || shape.size() > 3) return null;
            var symbols = map(def.get("ingredients"));
            for (int y=0;y<shape.size();y++) {
                if (!(shape.get(y) instanceof String line) || line.length() > 3) return null;
                for (int x=0;x<line.length();x++) {
                    char symbol = line.charAt(x);
                    if (symbol == ' ') continue;
                    if (!(symbols.get(String.valueOf(symbol)) instanceof String ingredient)) return null;
                    grid.set(y*3+x,ingredient);
                }
            }
        } else return null;
        try { return ItemCraftingRecipe.parse(Map.of("mode",mode,"grid",grid,
            "amount",def.getOrDefault("amount",1)),limit,custom); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    static Map<File,Map<String,Object>> edits(Snapshot snapshot, Object raw, Source destination, String itemId,
                                               Map<String,Object> item, int limit, Predicate<String> custom) {
        if (!(raw instanceof Map<?,?> form) || !snapshot.revision().equals(form.get("revision")))
            throw new IllegalArgumentException("A recipe changed elsewhere. Reload before saving.");
        if (!(form.get("changes") instanceof List<?> changes) || changes.size() > 24)
            throw new IllegalArgumentException("Save up to 24 recipe changes at a time.");
        Map<File,Map<String,Object>> files = new LinkedHashMap<>();
        var touched = new java.util.HashSet<String>();
        var used = new java.util.HashSet<String>();
        for (Source source : snapshot.sources()) for (Object table : ContentPackServiceImpl.configurationMap(source.config(),"recipes").values())
            used.addAll(map(table).keySet());
        for (Object rawChange : changes) {
            if (!(rawChange instanceof Map<?,?> change) || !(change.get("key") instanceof String key) ||
                (!key.isEmpty() && !touched.add(key))) throw new IllegalArgumentException("Invalid recipe change.");
            Row row = snapshot.rows().stream().filter(candidate -> candidate.key().equals(key)).findFirst().orElse(null);
            if (!key.isEmpty() && (row == null || !row.editable()))
                throw new IllegalArgumentException("That recipe can’t be changed from this item.");
            Source source = row == null || row.source() == null ? destination : row.source();
            ItemCraftingRecipe updated = Boolean.TRUE.equals(change.get("remove")) ? null :
                ItemCraftingRecipe.parse(change,limit,custom);
            if (row == null && updated == null) continue;
            if (row != null && row.source() == null) item.remove(ItemCraftingRecipe.FIELD);
            if (updated == null && row != null && row.source() == null) continue;
            var recipes = files.computeIfAbsent(source.file(),file -> new LinkedHashMap<>(ContentPackServiceImpl.configurationMap(source.config(),"recipes")));
            String id = row == null || row.source() == null ? availableId(used,itemId) : row.id();
            if (row != null && row.source() != null) {
                var table = map(recipes.get(row.mode()));
                table.remove(id);
                if (table.isEmpty()) recipes.remove(row.mode()); else recipes.put(row.mode(),table);
            }
            if (updated == null) continue;
            var table = map(recipes.get(updated.mode()));
            if (table.containsKey(id)) throw new IllegalArgumentException("Another recipe already uses that ID.");
            table.put(id,encode(updated,row == null ? Map.of() : row.original(),itemId));
            recipes.put(updated.mode(),table);
        }
        return files;
    }

    private static String availableId(java.util.Set<String> used,String item) {
        String prefix = "item_editor_" + local(item).replaceAll("[^a-z0-9_-]","_");
        String id = prefix;
        for (int n=2;!used.add(id);n++) id=prefix+"_"+n;
        return id;
    }

    static Map<String,Object> encode(ItemCraftingRecipe pattern, Map<String,Object> preserved, String itemId) {
        var row = new LinkedHashMap<>(preserved);
        row.putIfAbsent("result", itemId.startsWith("stemcraft:") ? itemId : "stemcraft:" + local(itemId));
        row.put("amount",pattern.amount());
        if ("shaped".equals(pattern.mode())) {
            row.put("shape",pattern.shape());
            var ingredients = new LinkedHashMap<String,String>();
            pattern.ingredients().forEach((symbol,ingredient) -> ingredients.put(String.valueOf(symbol),ingredient));
            row.put("ingredients",ingredients);
        } else {
            row.remove("shape");
            row.put("ingredients",List.copyOf(pattern.ingredients().values()));
        }
        return row;
    }

    static Map<String,Object> map(Object raw) {
        var result = new LinkedHashMap<String,Object>();
        if (raw instanceof Map<?,?> values) values.forEach((key,value) -> result.put(String.valueOf(key),value));
        return result;
    }
}
