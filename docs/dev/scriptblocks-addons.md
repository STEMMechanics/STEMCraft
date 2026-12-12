# Add a ScriptBlocks action

A ScriptBlocks **workspace** belongs to something in the game. An **event**
is something that happens to it. An **action** is a block that makes
something happen.

| Editing | Event | What the event gives the action |
| --- | --- | --- |
| An ordinary custom item | A player uses the item | The player |
| A Citizens NPC | A player right-clicks the NPC | The player and the NPC |

The editor does not guess these details from the name of a block. The plugin
that opens the workspace creates a `ScriptContext` with the target kind,
stable ID and capabilities, then supplies its event IDs. For instance, the
ordinary item host uses the kind `minecraft:item` and capability `player`. The Citizens
host uses `citizens:npc`. The target ID says which item or NPC owns the
script. It is not a player name or an ID typed into a Blockly input.

## A first action

An action has a stable namespaced ID, a label, a list of simple inputs, a
`supports` check, and a `run` method. This short example registers a message
block for the ordinary item-use event. In a real plugin, keep the action
instance so you can unregister it on disable.

```java
import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptInput;
import org.bukkit.entity.Player;
import java.util.List;
import java.util.Map;

final class GreetAction implements ScriptAction {
    public String id() { return "myaddon:greet"; }
    public String label() { return "say hello"; }
    public List<ScriptInput> inputs() {
        return List.of(ScriptInput.text("message", "message"));
    }

    public boolean supports(ScriptContext context, String eventId) {
        return context.targetKind().equals(ScriptContext.ITEM)
            && eventId.equals("item-use")
            && context.capabilities().contains("player");
    }

    public void run(ScriptEvent event, Map<String, Object> args) {
        event.value("player", Player.class).ifPresent(player ->
            player.sendMessage((String) args.get("message")));
    }
}
```

In `onEnable`, get `STEMCraftAPI.api().rules().scriptBlocks()` and call
`register(action)`. If it returns false, another plugin may already own
that ID. In `onDisable`, call `unregister(action)` with that same instance.
Keep `supports` side-effect free. It runs when building the palette as well
as during validation. Do game work in `run`, on the server thread.

## If your plugin owns an editor

1. Create the context from the actual server object, not from the request body.
2. Describe the events you actually fire with `ScriptHat`. Use an empty
   `allowedKinds` set for any context, or list specific kinds such as
   `Set.of("citizens:npc")`. Pass those hats to
   `eventCatalogue(context, rootContext, hostEvents)`. It returns only the hats
   available for this context, plus actions that work under at least one of
   those hats. A hat does not appear just because its addon is installed.
3. Pass the hats and actions to `workspace(...)`. Use a separate root type
   and root context for your script. Set the `extension-only` workspace option
   to limit the palette to the blocks the host explicitly supplied.
4. Before saving, check the editor user's permissions and the revision of
   the object. Validate each action with its **enclosing** event ID using
   `validate(...)`. Your plugin decides where to store the script.
5. When an actual game event fires, construct a `ScriptEvent` from the game
   objects and call `execute(...)`. The registry checks the scope and inputs
   again. It never executes JavaScript sent by a browser. Missing or disabled
   addons cannot run their blocks.

The first extension hosts are ordinary item scripts and the Citizens example.
The consumable, sword, armour and mob editors identify their own workspace
kinds, but their existing interpreters do not dispatch extension actions yet.
This avoids showing blocks that cannot run. Providers can currently add
statements with literal text inputs; new reporters and value sockets need an
additional API contract.

See the [Citizens example](../../examples/citizens-editor/README.md) for
a separately compiled plugin that uses the real NPC click event.

## Player lists

List variables start fresh on each event. For example, under an item-use hat:

1. Set list `team` to **online players**.
2. Remove a player from `team` by name, or use `current` for the current player.
3. **Tell** the named list `team`: “Ready?”

A player cannot be added twice. An offline or non-player entry is skipped
without preventing other recipients from receiving the message. Where
the editor offers **for each entry**, combine it with **if** and add the
current player to a separate list to select players by conditions such as
health or inventory. The Citizens example only offers its own NPC dialogue
action and does not currently include the core Lists palette.
