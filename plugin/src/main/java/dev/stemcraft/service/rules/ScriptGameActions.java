package dev.stemcraft.service.rules;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptInput;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Bind the games primitives to the same validated add-on action path used by the editor. */
final class ScriptGameActions {
    private static final String HOST_PERMISSION = "stemcraft.scriptblocks.round.host";
    private static final Set<String> DOMAINS = Set.of("minecraft:world","minecraft:server","minecraft:player",
        "minecraft:item","citizens:npc");
    private static final ScriptInput KEY = new ScriptInput("key","key",true,65);
    private static final ScriptInput ROUND = new ScriptInput("round","round",true,65);
    private static final ScriptInput TEAM = new ScriptInput("team","team",true,16);
    private final STEMCraft plugin;
    private static final ScriptRounds<Location> rounds = new ScriptRounds<>();

    static void clearRounds() { rounds.clear(); }

    static void addRoundScore(Player player,String round,double points) {
        if (player == null || !player.isOnline() || player.isDead() || player.hasMetadata("NPC")
            || player.getGameMode() == org.bukkit.GameMode.SPECTATOR
            || points < 1 || points > RuleRoundScore.MAX_POINTS || points != Math.rint(points)) return;
        rounds.score(new ScriptRounds.Id(player.getWorld().getUID(),round),player.getUniqueId(),(int)points);
    }

    static String roundTeam(Player player,String id) {
        return rounds.team(new ScriptRounds.Id(player.getWorld().getUID(),RulePlayerData.key(id)),player.getUniqueId());
    }

    ScriptGameActions(STEMCraft plugin) { this.plugin = plugin; }

    void register(ScriptBlocks registry) {
        add(registry,"set-progress","Set my progress",List.of(KEY,ScriptInput.message("value","to",RulePlayerData.MAX_VALUE)),
            (player,args) -> RulePlayerData.progress(player,RulePlayerData.key(args.get("key")),text(args,"value")));
        add(registry,"clear-progress","Clear my progress",List.of(KEY),
            (player,args) -> RulePlayerData.progress(player,RulePlayerData.key(args.get("key")),""));
        add(registry,"award-badge","Award player badge",List.of(new ScriptInput("badge","badge ID",true,40)),(player,args) -> {
            if (!plugin.entitlements().grantScriptBadge(player.getUniqueId(),text(args,"badge")))
                throw new IllegalArgumentException("That badge is not enabled for ScriptBlocks or grants a permission.");
        });
        add(registry,"open-round","Open a round with my location as start",List.of(ROUND),(player,args) -> {
            if (!hostPermission(player)) return;
            var start = player.getLocation().toCenterLocation();
            start.setY(player.getLocation().getBlockY());
            if (!safeStart(start)) throw new IllegalArgumentException("Stand on a clear, safe starting block first.");
            rounds.open(round(player,args),player.getUniqueId(),start);
        });
        add(registry,"join-round","Join a round",List.of(ROUND,TEAM),(player,args) ->
            rounds.join(round(player,args),player.getUniqueId(),text(args,"team")));
        add(registry,"leave-round","Leave a round",List.of(ROUND),(player,args) ->
            rounds.leave(round(player,args),player.getUniqueId()));
        add(registry,"score-point","Add a point to my score",List.of(ROUND),(player,args) ->
            rounds.score(round(player,args),player.getUniqueId()));
        add(registry,"show-round-scores","Show scores to everyone in the round",List.of(ROUND),(player,args) -> {
            if (!hostPermission(player)) return;
            var id = round(player,args);
            var result = rounds.results(id,player.getUniqueId());
            if (result == null) return;
            for (UUID uuid : result.members()) {
                var member = Bukkit.getPlayer(uuid);
                if (member == null || !member.getWorld().getUID().equals(id.world())) continue;
                member.sendMessage(Component.text("Round scores: " + result.teamScores() + ". Your score: "
                    + result.playerScores().getOrDefault(uuid,0) + "."));
            }
        });
        add(registry,"reset-round","Reset scores and return players to start",List.of(ROUND),(player,args) -> {
            if (!hostPermission(player)) return;
            var id = round(player,args);
            var start = rounds.start(id,player.getUniqueId());
            if (start == null) return;
            if (!safeStart(start)) throw new IllegalArgumentException("The round start is no longer safe. Scores were not changed.");
            for (UUID uuid : rounds.reset(id,player.getUniqueId())) {
                var participant = Bukkit.getPlayer(uuid);
                if (participant != null && participant.isOnline() && participant.getWorld().getUID().equals(id.world()))
                    participant.teleport(start.clone(),org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
        });
        add(registry,"close-round","Close a round",List.of(ROUND),(player,args) -> {
            if (hostPermission(player)) rounds.close(round(player,args),player.getUniqueId());
        });
    }

    private static boolean safeStart(Location position) {
        return position.getWorld().isChunkLoaded(position.getBlockX() >> 4,position.getBlockZ() >> 4)
            && position.getWorld().getWorldBorder().isInside(position)
            && position.getBlockY() > position.getWorld().getMinHeight()
            && position.getBlockY()+1 < position.getWorld().getMaxHeight()
            && position.getBlock().isPassable() && !position.getBlock().isLiquid()
            && position.clone().add(0,1,0).getBlock().isPassable() && !position.clone().add(0,1,0).getBlock().isLiquid()
            && position.clone().subtract(0,1,0).getBlock().getType().isSolid();
    }

    private static ScriptRounds.Id round(Player player, Map<String,Object> args) {
        return new ScriptRounds.Id(player.getWorld().getUID(),RulePlayerData.key(args.get("round")));
    }

    private static boolean hostPermission(Player player) {
        if (player.hasPermission(HOST_PERMISSION)) return true;
        player.sendMessage(Component.text("A round host needs permission to do that."));
        return false;
    }

    private static String text(Map<String,Object> args,String key) { return (String)args.get(key); }

    private static void add(ScriptBlocks registry,String id,String label,List<ScriptInput> fields,
                            BiConsumer<Player,Map<String,Object>> execute) {
        registry.register(new ScriptAction() {
            @Override public String id() { return "stemcraft:" + id; }
            @Override public String label() { return label; }
            @Override public List<ScriptInput> inputs() { return fields; }
            @Override public boolean supports(ScriptContext scope,String event) {
                // Never expose these actions on a playerless clock/mob signal or repeating gear hat.
                return DOMAINS.contains(scope.targetKind()) && scope.capabilities().contains("player")
                    && !event.startsWith("mob-") && !event.startsWith("world-")
                    && (!ScriptContext.ITEM.equals(scope.targetKind()) || Set.of("item-use","item-projectile-impact").contains(event));
            }
            @Override public void run(ScriptEvent event,Map<String,Object> args) {
                var player = event.value("player",Player.class).orElse(null);
                if (player != null && player.isOnline() && !player.hasMetadata("NPC")) execute.accept(player,args);
            }
        });
    }
}
