package dev.stemcraft.example.citizens;

import com.google.gson.Gson;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptHat;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import net.citizensnpcs.api.event.NPCRightClickEvent;
import net.citizensnpcs.api.npc.NPC;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stores bounded, versioned NPC right-click scripts in Citizens' own persistent metadata. */
final class CitizensNpcScripts {
    static final String FIELD = "npcScript";
    static final String REVISION = "scriptRevision";
    static final String METADATA = "stemcraft-editor-scriptblocks";
    static final String ROOT = "citizens:npc-events";
    static final String ROOT_CONTEXT = "NPC_SCRIPT";
    static final String BODY_CONTEXT = "NPC_CLICK";
    private static final ScriptHat RIGHT_CLICK = new ScriptHat(CitizensScriptActions.CLICK, "When {player} right-clicks {npc}",
        "", BODY_CONTEXT, Map.of("player", "player", "npc", "npc"), Set.of(CitizensScriptActions.NPC_CONTEXT));
    private static final ScriptHat ANSWER = replyHat(CitizensDialogue.ANSWER, "When {player} answers", "NPC_ANSWER");
    private static final ScriptHat CHOICE = replyHat(CitizensDialogue.CHOICE, "When {player} chooses", "NPC_CHOICE");
    private static final List<ScriptHat> HATS = List.of(RIGHT_CLICK, ANSWER, CHOICE);

    private record Program(String event, List<?> body) { }

    private static ScriptHat replyHat(String id, String label, String body) {
        return new ScriptHat(id,label,"",body,Map.of("player","player","npc","npc","reply","reply"),
            Set.of(CitizensScriptActions.NPC_CONTEXT));
    }
    private static final int MAX_HATS = 4;
    private static final Gson GSON = new Gson();
    private static final List<?> EMPTY = List.of();

    private CitizensNpcScripts() { }

    static String saved(NPC npc) {
        Object value = npc.data().get(METADATA);
        return value instanceof String text ? text : "";
    }

    static Object load(String raw) {
        if (raw.isBlank()) return EMPTY;
        if (raw.length() > 16_384) throw new IllegalArgumentException("Stored NPC script is too large.");
        return GSON.fromJson(raw,List.class);
    }

    static String revision(NPC npc) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                (npc.getUniqueId() + "\n" + saved(npc)).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException("SHA-256 unavailable",error); }
    }

    static WebViewField field(ScriptBlocks blocks,NPC npc,Object saved) {
        var context = CitizensScriptActions.npcContext(npc);
        var catalogue = new ArrayList<>(blocks.eventCatalogue(context, ROOT_CONTEXT, HATS));
        catalogue.addAll(blocks.sharedCatalogue(BODY_CONTEXT).stream().map(block -> {
            var common = new java.util.LinkedHashMap<>(block);
            if (common.get("contexts") instanceof List<?> contexts && contexts.contains(BODY_CONTEXT))
                common.put("contexts",HATS.stream().map(ScriptHat::bodyContext).toList());
            return Map.copyOf(common);
        }).toList());
        return blocks.workspace(FIELD,saved,catalogue,Map.of("root-type",ROOT,
            "root-context",ROOT_CONTEXT,"root-default",Map.of("type",ROOT),"max-blocks",24,"max-depth",6,
            "workspace-context",context,"reporters",blocks.sharedReporters(),"workspace-notes",true,"workspace-layout",true));
    }

    static List<List<?>> check(ScriptBlocks blocks,NPC npc,Object raw) {
        return programs(blocks,npc,raw).stream().map(Program::body).toList();
    }

    private static List<Program> programs(ScriptBlocks blocks,NPC npc,Object raw) {
        if (!(raw instanceof List<?> roots) || roots.size() > 1) throw invalid();
        if (roots.isEmpty()) return List.of();
        if (!(roots.getFirst() instanceof Map<?,?> root) || !ROOT.equals(root.get("type")) ||
            !Set.of("type","children",ScriptWorkspaceNotes.KEY,ScriptWorkspaceLayout.KEY).containsAll(root.keySet()) ||
            !(root.get("children") instanceof List<?> hats) || hats.size() > MAX_HATS) throw invalid();
        List<Program> programs = new ArrayList<>();
        for (Object candidate : hats) {
            if (!(candidate instanceof Map<?,?> hat) ||
                !Set.of("type","children").containsAll(hat.keySet())) throw invalid();
            String event = HATS.stream().map(ScriptHat::id).filter(id -> id.equals(hat.get("type")))
                .findFirst().orElseThrow(CitizensNpcScripts::invalid);
            Object children = hat.containsKey("children") ? hat.get("children") : EMPTY;
            if (!(children instanceof List<?> body)) throw invalid();
            if (!body.isEmpty()) programs.add(new Program(event,List.copyOf(body)));
        }
        int budget = 23 - hats.size();
        for (Program program : programs) {
            budget = countBlocks(program.body(),budget,3);
            blocks.validateShared(program.body(),CitizensScriptActions.npcContext(npc,program.event()),program.event());
        }
        return List.copyOf(programs);
    }

    private static int countBlocks(List<?> nodes,int budget,int depth) {
        if (depth > 6) throw invalid();
        for (Object node : nodes) {
            if (--budget < 0 || !(node instanceof Map<?,?> block)) throw invalid();
            if (block.get("children") instanceof List<?> children && !children.isEmpty())
                budget = countBlocks(children,budget,depth+1);
            if (block.get("otherwise") instanceof List<?> otherwise && !otherwise.isEmpty())
                budget = countBlocks(otherwise,budget,depth+1);
        }
        return budget;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Use up to four NPC events and 24 blocks.");
    }

    static void dispatch(ScriptBlocks blocks,NPCRightClickEvent click) {
        dispatch(blocks,click.getNPC(),click.getClicker(),CitizensScriptActions.CLICK,null);
    }

    static void dispatch(ScriptBlocks blocks,NPC npc,org.bukkit.entity.Player player,String eventId,String reply) {
        String raw = saved(npc);
        if (!npc.isSpawned() || raw.isBlank() || !player.isOnline()) return;
        Map<String,Object> values = new java.util.LinkedHashMap<>(Map.of("player",player,"npc",npc));
        if (reply != null) values.put("reply",reply);
        String name = npc.getName();
        if (name != null) values.put("npc-name",name);
        var entity = npc.getEntity();
        var location = entity == null ? npc.getStoredLocation() : entity.getLocation();
        if (location != null) values.put("npc-location",location);
        var event = new ScriptEvent(CitizensScriptActions.npcContext(npc,eventId),eventId,values);
        for (var program : programs(blocks,npc,load(raw)))
            if (eventId.equals(program.event())) blocks.runShared(program.body(),event);
    }
}
