package dev.stemcraft.example.citizens;

import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptInput;
import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Small, namespaced ScriptBlocks actions provided by this add-on, not by STEMCraft core. */
final class CitizensScriptActions {
    static final String CLICK = "citizens:right-click";
    static final String NPC_CONTEXT = "citizens:npc";
    static final String SPEAK = "citizens:say";
    static final String NEARBY = "citizens:nearby-say";

    private CitizensScriptActions() { }

    static ScriptContext npcContext(NPC npc) {
        return new ScriptContext(NPC_CONTEXT,npc.getUniqueId().toString(),Set.of("player","npc"));
    }

    static ScriptContext npcContext(NPC npc,String eventId) {
        return CLICK.equals(eventId) ? npcContext(npc)
            : new ScriptContext(NPC_CONTEXT,npc.getUniqueId().toString(),Set.of("player","npc","reply"));
    }

    static List<ScriptAction> examples() { return List.of(new Say(false),new Say(true)); }

    private record Say(boolean nearby) implements ScriptAction {
        @Override public String id() { return nearby ? NEARBY : SPEAK; }
        @Override public String label() { return nearby ? "Ask the nearest NPC to say" : "Make"; }
        @Override public List<ScriptInput> inputs() {
            return nearby ? List.of(new ScriptInput("message","Message",true,160)) :
                List.of(ScriptInput.npc("npc","NPC"),ScriptInput.message("message","say",160),
                    ScriptInput.player("player","to"));
        }
        @Override public boolean supports(ScriptContext context, String eventId) {
            if (!context.capabilities().contains("player")) return false;
            return nearby ? ScriptContext.ITEM.equals(context.targetKind()) && "item-use".equals(eventId)
                : NPC_CONTEXT.equals(context.targetKind()) && context.capabilities().contains("npc");
        }
        @Override public void run(ScriptEvent event, Map<String,Object> args) {
            // Old saved action rows have only a literal message. Explicit selections never fall
            // back if a reporter supplied a value of the wrong type.
            boolean legacy = !args.containsKey("npc") && !args.containsKey("player");
            Object actor = nearby || legacy ? event.values().get("player") : args.get("player");
            Object raw = args.get("message");
            if (!(actor instanceof Player player) || !player.isOnline() || !player.isValid() ||
                !(raw instanceof String message) || message.isBlank() || message.length() > 160) return;
            Object speaker = legacy ? event.values().get("npc") : args.get("npc");
            NPC npc = nearby ? nearbyNpc(player) : speaker instanceof NPC selected ? selected : null;
            if (npc == null || !npc.isSpawned()) return;
            player.sendMessage(Component.text(npc.getName() + ": " + message.strip()));
        }
    }

    private static NPC nearbyNpc(Player player) {
        var origin = player.getLocation();
        var registry = CitizensAPI.getNPCRegistry();
        NPC best = null;
        double closest = 64;
        int checked = 0;
        for (var entity : player.getNearbyEntities(8,8,8)) {
            if (++checked > 128) break;
            NPC candidate = registry.getNPC(entity);
            if (candidate == null || !candidate.isSpawned() || !entity.isValid()) continue;
            double distance = entity.getLocation().distanceSquared(origin);
            if (distance <= closest) {
                closest = distance;
                best = candidate;
            }
        }
        return best;
    }
}
