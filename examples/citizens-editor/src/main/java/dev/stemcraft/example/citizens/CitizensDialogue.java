package dev.stemcraft.example.citizens;

import dev.stemcraft.api.service.dialog.DialogService;
import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptInput;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Private, one-shot NPC questions. No public chat listener or player commands are needed. */
final class CitizensDialogue {
    static final String ANSWER = "citizens:answer";
    static final String CHOICE = "citizens:choice";
    private static final long TIMEOUT = Duration.ofSeconds(45).toNanos();
    private static final int MAX_PENDING = 512;

    private final DialogService dialogs;
    private final ScriptBlocks blocks;
    private final java.util.function.Supplier<List<String>> tourWorlds;
    // DialogService delivers both Java and Bedrock callbacks on the server thread.
    private final Map<UUID, Prompt> pending = new HashMap<>();
    private boolean closed;

    CitizensDialogue(DialogService dialogs, ScriptBlocks blocks,java.util.function.Supplier<List<String>> tourWorlds) {
        this.dialogs = dialogs;
        this.blocks = blocks;
        this.tourWorlds = tourWorlds;
    }

    List<ScriptAction> actions() { return List.of(new Ask(false),new Ask(true),new Tour(),new PrivateSound()); }

    void close() {
        closed = true;
        pending.clear();
    }

    private record Prompt(long openedAt, String revision) {
        boolean expired(long now) { return now - openedAt >= TIMEOUT; }
    }

    private final class Ask implements ScriptAction {
        private final boolean choices;

        private Ask(boolean choices) { this.choices = choices; }

        @Override public String id() { return choices ? "citizens:offer-choices" : "citizens:ask-player"; }

        @Override public String label() { return choices ? "Offer choices to" : "Ask"; }

        @Override public List<ScriptInput> inputs() {
            var player = ScriptInput.player("player","player");
            var question = ScriptInput.message("question","question",160);
            return choices ? List.of(player,question,ScriptInput.message("first","choice 1",48),
                ScriptInput.message("second","choice 2",48)) : List.of(player,question);
        }

        @Override public boolean supports(ScriptContext context, String eventId) {
            return CitizensScriptActions.NPC_CONTEXT.equals(context.targetKind())
                && context.capabilities().containsAll(List.of("npc","player"));
        }

        @Override public void run(ScriptEvent event, Map<String,Object> args) {
            if (closed || !(event.values().get("npc") instanceof NPC npc)
                || !(args.get("player") instanceof Player player)
                || !player.equals(event.values().get("player")) || !closeEnough(player,npc)) return;
            if (!(args.get("question") instanceof String question)) return;
            long now = System.nanoTime();
            pending.values().removeIf(prompt -> prompt.expired(now));
            UUID id = player.getUniqueId();
            if (pending.size() >= MAX_PENDING && !pending.containsKey(id)) return;

            var prompt = new Prompt(now,CitizensNpcScripts.revision(npc));
            var builder = dialogs.create(id()).title(Component.text(npc.getName()))
                .body(Component.text(question))
                .cancel(Component.text("Cancel"),() -> pending.remove(id,prompt));
            if (choices) {
                if (!(args.get("first") instanceof String first) || !(args.get("second") instanceof String second)
                    || first.equals(second)) return;
                builder.action(Component.text(first),() -> reply(npc,player,prompt,CHOICE,first))
                    .action(Component.text(second),() -> reply(npc,player,prompt,CHOICE,second));
            } else {
                builder.textInput("answer",Component.text("Your answer"),"",80)
                    .submit(Component.text("Answer"),response -> {
                        if (player.equals(response.player())) reply(npc,player,prompt,ANSWER,response.text("answer"));
                    });
            }

            pending.put(id,prompt);
            if (!builder.open(player)) {
                pending.remove(id,prompt);
                player.sendMessage(Component.text("This NPC couldn't open a question on your device."));
            }
        }
    }

    private final class Tour implements ScriptAction {
        @Override public String id() { return "citizens:offer-world-tour"; }
        @Override public String label() { return "Offer workshop worlds to"; }
        @Override public List<ScriptInput> inputs() { return List.of(ScriptInput.player("player","player")); }
        @Override public boolean supports(ScriptContext context,String event) {
            return CitizensScriptActions.NPC_CONTEXT.equals(context.targetKind());
        }
        @Override public void run(ScriptEvent event,Map<String,Object> args) {
            if (closed || !(event.values().get("npc") instanceof NPC npc)
                || !(args.get("player") instanceof Player player)
                || !player.equals(event.values().get("player")) || !closeEnough(player,npc)) return;
            var worlds = tourWorlds.get().stream().distinct().limit(6).map(Bukkit::getWorld)
                .filter(java.util.Objects::nonNull).filter(world -> safeArrival(world) != null).toList();
            if (worlds.isEmpty()) {
                player.sendMessage(Component.text("No workshop worlds are open for this tour yet."));
                return;
            }
            long now = System.nanoTime();
            pending.values().removeIf(prompt -> prompt.expired(now));
            UUID id = player.getUniqueId();
            if (pending.size() >= MAX_PENDING && !pending.containsKey(id)) return;
            var prompt = new Prompt(now,CitizensNpcScripts.revision(npc));
            var builder = dialogs.create(id()).title(Component.text("Workshop worlds"))
                .body(Component.text("Choose a world to visit."))
                .cancel(Component.text("Cancel"),() -> pending.remove(id,prompt));
            for (World world : worlds) builder.action(Component.text(world.getName()),() -> {
                if (!accept(npc,player,prompt)) return;
                Location arrival = tourWorlds.get().contains(world.getName()) ? safeArrival(world) : null;
                if (arrival == null || !player.teleport(arrival))
                    player.sendMessage(Component.text("That workshop world is not ready for visitors."));
            });
            pending.put(id,prompt);
            if (!builder.open(player)) pending.remove(id,prompt);
        }
    }

    private static Location safeArrival(World world) {
        if (Bukkit.getWorld(world.getUID()) != world) return null;
        Location feet = world.getSpawnLocation().toBlockLocation().add(.5,0,.5);
        if (feet.getBlockY() <= world.getMinHeight() || feet.getBlockY() >= world.getMaxHeight()-1
            || !world.getWorldBorder().isInside(feet)
            || !world.isChunkLoaded(feet.getBlockX() >> 4,feet.getBlockZ() >> 4)) return null;
        var head = feet.clone().add(0,1,0).getBlock();
        var floor = feet.clone().subtract(0,1,0).getBlock();
        return feet.getBlock().getType().isAir() && head.getType().isAir()
            && floor.getType().isSolid() && !SetOfHazards.FLOOR.contains(floor.getType()) ? feet : null;
    }

    private static final class SetOfHazards {
        private static final java.util.Set<org.bukkit.Material> FLOOR = java.util.Set.of(
            org.bukkit.Material.MAGMA_BLOCK, org.bukkit.Material.CACTUS,
            org.bukkit.Material.CAMPFIRE, org.bukkit.Material.SOUL_CAMPFIRE);
    }

    private static final class PrivateSound implements ScriptAction {
        @Override public String id() { return "citizens:play-private-sound"; }
        @Override public String label() { return "Play a sound only to"; }
        @Override public List<ScriptInput> inputs() {
            return List.of(ScriptInput.player("player","player"),ScriptInput.message("sound","chime, bell, or pop",12));
        }
        @Override public boolean supports(ScriptContext context,String event) {
            return CitizensScriptActions.NPC_CONTEXT.equals(context.targetKind());
        }
        @Override public void run(ScriptEvent event,Map<String,Object> args) {
            if (!(event.values().get("npc") instanceof NPC npc) || !(args.get("player") instanceof Player player)
                || !player.equals(event.values().get("player")) || !closeEnough(player,npc)
                || !(args.get("sound") instanceof String name)) return;
            Sound sound = switch (name.strip().toLowerCase(java.util.Locale.ROOT)) {
                case "chime" -> Sound.BLOCK_NOTE_BLOCK_CHIME;
                case "bell" -> Sound.BLOCK_NOTE_BLOCK_BELL;
                case "pop" -> Sound.ENTITY_ITEM_PICKUP;
                default -> null;
            };
            if (sound != null) player.playSound(player.getLocation(),sound,SoundCategory.PLAYERS,.5f,1);
        }
    }

    private void reply(NPC npc, Player player, Prompt prompt, String event, String answer) {
        if (!accept(npc,player,prompt) || answer.length() > 80) return;
        try {
            CitizensNpcScripts.dispatch(blocks,npc,player,event,answer);
        } catch (RuntimeException failure) {
            player.sendMessage(Component.text("This NPC couldn't run the next part of its script."));
        }
    }

    private boolean accept(NPC npc,Player player,Prompt prompt) {
        // Never let an earlier dialog, another player, or a pre-edit script trigger a response.
        UUID id = player.getUniqueId();
        if (pending.get(id) != prompt) return false;
        pending.remove(id);
        return !prompt.expired(System.nanoTime()) && closeEnough(player,npc)
            && prompt.revision().equals(CitizensNpcScripts.revision(npc));
    }

    private static boolean closeEnough(Player player, NPC npc) {
        if (!player.isOnline() || !npc.isSpawned() || npc.getEntity() == null) return false;
        Location origin = npc.getEntity().getLocation();
        Location target = player.getLocation();
        return origin.getWorld() != null && origin.getWorld().equals(target.getWorld())
            && origin.distanceSquared(target) <= 64;
    }
}
