package dev.stemcraft.api.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;

import java.util.List;
import java.util.Map;

/** Extensible ScriptBlocks catalogue, validation and dispatch shared by domain-owned workspaces. */
public interface ScriptBlocks {
    ScriptBlocks UNAVAILABLE = new ScriptBlocks() {
        @Override public boolean register(ScriptAction action) { return false; }
        @Override public boolean unregister(ScriptAction action) { return false; }
        @Override public List<ScriptAction> actions(ScriptContext context, String eventId) { return List.of(); }
        @Override public void validate(String id, ScriptContext context, String eventId, Map<String, ?> args) {
            throw new IllegalArgumentException("ScriptBlocks actions are not available.");
        }
        @Override public void execute(String id, ScriptEvent event, Map<String, ?> args) {
            throw new IllegalArgumentException("ScriptBlocks actions are not available.");
        }
        @Override public List<Map<String, Object>> catalogue(ScriptContext context, Map<String, String> eventIdsToBlocklyContexts) {
            return List.of();
        }
        @Override public WebViewField workspace(String name, Object program, List<Map<String, Object>> catalogue,
                                                Map<String, Object> options) {
            return WebViewField.readOnlyText(name, "ScriptBlocks", "ScriptBlocks is not available.");
        }
    };

    /** Register once per stable ID; a collision returns false and never replaces the current action. */
    boolean register(ScriptAction action);

    /** Unregister only the same instance originally registered. */
    boolean unregister(ScriptAction action);

    /** Return registered actions applicable for this host context and event, in ID order. */
    List<ScriptAction> actions(ScriptContext context, String eventId);

    /**
     * Validate the action ID, event scope and arguments without running the action.
     * Throws IllegalArgumentException on an unknown or inapplicable action or invalid arguments.
     */
    void validate(String id, ScriptContext context, String eventId, Map<String, ?> args);

    /** Recheck scope and arguments on the server thread, then invoke the registered action. */
    void execute(String id, ScriptEvent event, Map<String, ?> args);

    /**
     * Produce action descriptors for Blockly. Each trusted domain event maps
     * to the workspace branch label used in the Blockly descriptor.
     */
    List<Map<String, Object>> catalogue(ScriptContext context, Map<String, String> eventIdsToBlocklyContexts);

    /**
     * Build a palette from the events this host implements. An event that
     * supports the context still needs to be supplied by the host to appear.
     */
    default List<Map<String, Object>> eventCatalogue(ScriptContext context, String rootContext,
                                                     List<ScriptHat> hostEvents) {
        var palette = new java.util.ArrayList<Map<String, Object>>();
        var branches = new java.util.LinkedHashMap<String, String>();
        for (ScriptHat hat : hostEvents) {
            if (!hat.supports(context)) continue;
            if (branches.putIfAbsent(hat.id(), hat.bodyContext()) != null) {
                throw new IllegalArgumentException("Duplicate ScriptBlocks event: " + hat.id());
            }
            palette.add(hat.descriptor(rootContext));
        }
        palette.addAll(catalogue(context, branches));
        return List.copyOf(palette);
    }

    /** Core blocks with a palette compatible with a player-driven event body. */
    default List<Map<String, Object>> sharedCatalogue(String branchContext) { return List.of(); }

    /** Reporter definitions for the shared workspace. */
    default List<Map<String, Object>> sharedReporters() { return List.of(); }

    /** Validate an event body, including registered actions nested inside core blocks. */
    default void validateShared(List<?> program, ScriptContext context, String eventId) {
        throw new IllegalStateException("The shared ScriptBlocks engine is not available.");
    }

    /** Run a validated body on the server thread. The host provides the event player. */
    default void runShared(List<?> program, ScriptEvent event) {
        throw new IllegalStateException("The shared ScriptBlocks engine is not available.");
    }

    /**
     * Open one stateful instance of a shared script. The host owns it for the
     * lifetime of its target and must never reuse it for a different instance.
     * Variables are kept between calls; event inputs and budgets are not.
     */
    default SharedSession openSharedSession() {
        throw new IllegalStateException("The stateful shared ScriptBlocks engine is not available.");
    }

    /** Execute an event body in one instance, on the server thread. */
    @FunctionalInterface
    interface SharedSession {
        void run(List<?> program, ScriptEvent event);
    }

    /**
     * Create a ScriptBlocks field from an editor program, full catalogue
     * (including host roots/event hats), and workspace options such as
     * `root-type`, `root-context`, and `root-default`. Domains still own persistence.
     */
    WebViewField workspace(String name, Object program, List<Map<String, Object>> catalogue, Map<String, Object> options);
}
