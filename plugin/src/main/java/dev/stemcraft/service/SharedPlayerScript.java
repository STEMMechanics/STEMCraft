package dev.stemcraft.service;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigSubscription;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One saved workspace and one in-memory instance per online player. */
final class SharedPlayerScript {
    private static final String FILE = "player-scripts.yml";
    private static final String SECTION = "shared";
    private static final String BLOCKS = "blocks";
    private static final String PATH = SECTION + "." + BLOCKS;
    private static final ScriptContext WORKSPACE = new ScriptContext("minecraft:player","players/shared",Set.of("player","block","mob","location","from","to"));
    private static final Program EMPTY = new Program(List.of(),Map.of());

    private final STEMCraft plugin;
    private final STEMCraftAPI api;
    private final ScriptBlocks scripts;
    private final ConfigFile file;
    private final ConfigSubscription changes;
    private final Map<UUID,ScriptBlocks.SharedSession> sessions = new HashMap<>();
    private final Set<String> reportedErrors = new HashSet<>();
    private Program program = EMPTY;
    private boolean available;
    private boolean error;

    private record Program(List<?> blocks,Map<String,List<List<?>>> events) {}

    SharedPlayerScript(STEMCraft plugin,STEMCraftAPI api) {
        this.plugin = plugin;
        this.api = api;
        scripts = api.rules().scriptBlocks();
        file = api.config().load(FILE);
        changes = file == null ? ConfigSubscription.noop() : file.onChange(SECTION,ignored -> reload());
        reload();
        if (file != null) api.config().watch(file);
    }

    void close() {
        changes.close();
        sessions.clear();
        reportedErrors.clear();
    }

    boolean available() { return available; }
    List<?> blocks() { return program.blocks(); }
    String revision() { return file == null ? "" : file.revision(); }
    boolean hasError() { return error; }

    WebViewField workspace() {
        return ScopeScriptBlocks.workspace(api,ScopeScriptBlocks.PLAYER,WORKSPACE,blocks());
    }

    private void reload() {
        if (file == null) return;
        available = !file.contains(SECTION) || file.isSection(SECTION);
        error = false;
        program = EMPTY;
        reportedErrors.clear();
        if (!available) {
            plugin.getLogger().warning("[player script] The shared configuration must be a section.");
            return;
        }
        try {
            var section = ContentPackServiceImpl.configurationMap(file,SECTION);
            if (section.containsKey(BLOCKS)) program = compile(section.get(BLOCKS));
        } catch (IllegalArgumentException failure) {
            error = true;
            plugin.getLogger().warning("[player script] " + failure.getMessage());
        }
    }

    private Program compile(Object value) {
        if (!(value instanceof List<?> blocks)) throw new IllegalArgumentException("Choose a valid ScriptBlocks workspace.");
        ScriptWorkspaceNotes.fromWorkspace(blocks);
        ScriptWorkspaceLayout.fromWorkspace(blocks);
        var events = ScopeScriptBlocks.readProgram(ScopeScriptBlocks.PLAYER,blocks);
        events.forEach((event,bodies) -> {
            for (var body : bodies) scripts.validateShared(body,eventContext(event),event);
        });
        return new Program(List.copyOf(blocks),events);
    }

    void save(List<?> blocks,String expectedRevision) {
        write(compile(blocks).blocks(),expectedRevision);
    }

    void delete(String expectedRevision) {
        write(null,expectedRevision);
    }

    private void write(List<?> blocks,String expectedRevision) {
        if (!available || file == null) throw new IllegalStateException("The player script is unavailable.");
        if (expectedRevision == null || !expectedRevision.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Reload the player script before saving.");
        // Only write the new path. Legacy UUID-keyed scripts remain on disk and never run.
        var edits = new LinkedHashMap<String,Object>();
        edits.put(PATH,blocks);
        var saved = file.saveValuesStrict(edits,expectedRevision);
        if (!saved.success()) throw new RevisionConflict(saved.message());
        reload();
    }

    static final class RevisionConflict extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RevisionConflict(String message) { super(message); }
    }

    /** Called before a real player's join hat, and whenever that player leaves. */
    void reset(UUID id) { sessions.remove(id); }

    private static ScriptContext eventContext(String event) {
        return new ScriptContext(WORKSPACE.targetKind(),WORKSPACE.targetId(),ScopeScriptBlocks.playerEventCapabilities(event));
    }

    boolean hasEvent(String event) { return program.events().containsKey(event); }

    void dispatch(String event,Player player,Map<String,Object> data) {
        if (!player.isOnline() || player.hasMetadata("NPC")) return;
        List<List<?>> bodies = program.events().getOrDefault(event,List.of());
        if (bodies.isEmpty()) return;
        UUID id = player.getUniqueId();
        var inputs = new LinkedHashMap<>(data);
        inputs.put("player",player);
        var invocation = new ScriptEvent(eventContext(event),event,inputs);
        try {
            var instance = sessions.computeIfAbsent(id,key -> scripts.openSharedSession());
            for (var body : bodies) instance.run(body,invocation);
        } catch (RuntimeException failure) {
            // One broken hat should not flood the log as other players hit it.
            if (reportedErrors.add(event))
                plugin.getLogger().warning("[player script] " + event + ": " + failure.getMessage());
        }
    }
}
