package dev.stemcraft.feature;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RulePositions;
import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import org.bukkit.FluidCollisionMode;
import org.bukkit.block.Block;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Item;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import dev.stemcraft.api.service.config.ConfigSubscription;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Material;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.block.data.type.Bed;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class ItemScriptBlocksFeature extends BaseFeature {
    private static final String HOLD_TASK = "item-scriptblocks:holding";
    private static final long HOLD_SCAN_TICKS = 5L;
    private static final long COOLDOWN_FEEDBACK_INTERVAL_MS = 2_000L;
    record Feedback(String cooldownSound, String warmUpSound, Particle warmUpParticle) { }

    record Policy(List<Pattern> worlds, int warmUp, int cooldown, boolean move, boolean damage, Feedback feedback) {
        boolean allows(String world) { return worlds.stream().anyMatch(pattern -> pattern.matcher(world).matches()); }
    }

    private enum HoldScope { HELD, CARRIED }

    record Definition(boolean deathDrop, Policy policy, Map<ItemScriptProgram.Trigger, ItemScriptProgram.EventProgram> events,
                      HoldScope scope, Map<String, Object> source) {
        ItemScriptProgram program() {
            var use = events.get(ItemScriptProgram.Trigger.USE);
            return use == null ? null : use.program();
        }
        boolean passive() {
            return events.containsKey(ItemScriptProgram.Trigger.HOLD_START)
                || events.containsKey(ItemScriptProgram.Trigger.WHILE_HELD)
                || events.containsKey(ItemScriptProgram.Trigger.WHILE_CARRIED);
        }

        boolean carried(ItemScriptProgram.Trigger trigger) {
            return trigger == ItemScriptProgram.Trigger.WHILE_CARRIED || scope == HoldScope.CARRIED;
        }
    }

    private static final int MAX_TRACKED_PROJECTILES = 2048;
    private static final long PROJECTILE_LIFETIME_MS = 120_000L;
    private record ProjectileValue(ItemStack item, Location location, Block block, boolean pearl) {}
    private record MiningKey(UUID owner, UUID world, int x,int y,int z) {
        static MiningKey of(Player player, Location at) {
            return new MiningKey(player.getUniqueId(),at.getWorld().getUID(),at.getBlockX(),at.getBlockY(),at.getBlockZ());
        }
    }
    private record MiningValue(String id, ItemStack tool, int tick) {}
    private record DropValue(BlockDropItemEvent event, ItemStack tool, List<ItemStack> staged) {}
    private final Map<MiningKey,MiningValue> mining = new HashMap<>();
    private record DroppedValue(String id,UUID owner,Item entity,int amount,long deadline) {}
    private final Map<UUID,DroppedValue> droppedItems=new HashMap<>();
    private record Shot(UUID player, String id, ItemStack item, long expiresAt) {}
    private record PearlTeleport(Location impact,long expiresAt) {}
    private final Map<UUID,Shot> shots = new LinkedHashMap<>();
    private final Map<UUID,PearlTeleport> pearlTeleports = new HashMap<>();

    private record HeldKey(String item, ItemScriptProgram.Trigger trigger) { }
    private record HeldState(Definition definition, long nextTick, ItemScriptProgram.GuardState guards) { }
    private record Running(String item, Definition definition) { }
    private record Cooldown(UUID player, String item) { }
    private record CooldownState(long expiresAt, long nextFeedbackAt) { }

    private Map<Path, Map<String, Definition>> known = Map.of();
    private Map<String, Definition> definitions = Map.of();
    private final Map<UUID, Running> casting = new HashMap<>();
    private record Waiting(long due, Running running, UUID world, Runnable resume) { }
    private final Map<UUID, Waiting> waiting = new HashMap<>();

    private final Map<UUID, Map<HeldKey, HeldState>> held = new HashMap<>();
    private boolean hasPassiveScripts;
    private boolean hasCarriedScripts;
    private boolean needsFineHoldScan;
    private long holdingTick;
    private boolean live;
    private boolean reloadQueued;
    private ConfigSubscription rootSubscription;
    private final Map<Cooldown, CooldownState> cooldowns = new HashMap<>();
    private final LongSupplier nowMillis;
    private final Set<String> reportedRuntimeErrors = new HashSet<>();

    public ItemScriptBlocksFeature(STEMCraftAPI api) { this(api, System::currentTimeMillis); }

    ItemScriptBlocksFeature(STEMCraftAPI api, LongSupplier nowMillis) {
        super(api);
        this.nowMillis = nowMillis;
    }

    @Override public boolean isEnabled() { return true; }

    @Override public void onEnable() {
        live = true;
        reloadScripts();
        var content = STEMCraft.getPlugin().contentPacks();
        if (content != null) {
            content.registerHandler("item-scriptblocks", id -> {
                queueScriptReload();
                return true;
            }, id -> queueScriptReload());
        }
        api.config().watch("config.yml");
        rootSubscription = api.config().onChange("config.yml", "custom-items", event -> queueScriptReload());
        api.tasks().repeating(HOLD_TASK, 1L, 1L, this::tickHeld);
        api.events().register(PlayerInteractEvent.class, this::interact, EventPriority.HIGH, false);
        api.events().register(PlayerLaunchProjectileEvent.class, event ->
            launch(event.getPlayer(),event.getProjectile(),event.getItemStack()), EventPriority.MONITOR,true);
        api.events().register(EntityShootBowEvent.class, event -> {
            if (event.getEntity() instanceof Player player && event.getProjectile() instanceof Projectile projectile) {
                ItemStack item = event.getConsumable();
                if (api.items().getCustomItemId(item) == null && projectile instanceof AbstractArrow arrow) item=arrow.getItemStack();
                if (api.items().getCustomItemId(item) == null) item=event.getBow();
                launch(player,projectile,item);
            }
        },EventPriority.MONITOR,true);
        api.events().register(ProjectileHitEvent.class, this::impact, EventPriority.MONITOR,true);
        api.events().register(BlockBreakEvent.class,this::snapshotMiningTool,EventPriority.MONITOR,true);
        api.events().register(PlayerDropItemEvent.class,this::trackDroppedItem,EventPriority.MONITOR,true);
        api.events().register(BlockDropItemEvent.class,this::miningDrops,EventPriority.HIGHEST,true);
        api.events().register(PlayerTeleportEvent.class, this::replacePearlTeleport, EventPriority.HIGHEST,true);
        api.events().register(PlayerMoveEvent.class, event -> {
            Running cast = casting.get(event.getPlayer().getUniqueId());
            if (cast != null && cast.definition().policy().move() && event.hasChangedPosition()) {
                cancel(event.getPlayer(), true);
            }
        }, EventPriority.MONITOR, true);
        api.events().register(EntityDamageEvent.class, event -> {
            if (event.getEntity() instanceof Player player && event.getFinalDamage() > 0) {
                Running cast = casting.get(player.getUniqueId());
                if (cast != null && cast.definition().policy().damage()) cancel(player, true);
            }
        }, EventPriority.MONITOR, true);
        api.events().register(PlayerTeleportEvent.class, event -> cancel(event.getPlayer(), true),
            EventPriority.MONITOR, true);
        api.events().register(PlayerChangedWorldEvent.class, event -> {
            waiting.remove(event.getPlayer().getUniqueId());
            cancel(event.getPlayer(), false);
        });
        api.events().register(PlayerQuitEvent.class, event -> {
            cancel(event.getPlayer(), false);
            held.remove(event.getPlayer().getUniqueId());
            waiting.remove(event.getPlayer().getUniqueId());
        });
        // Run before the graves feature reads the vanilla death-drop list.
        api.events().register(PlayerDeathEvent.class, event -> {
            cancel(event.getEntity(), false);
            held.remove(event.getEntity().getUniqueId());
            waiting.remove(event.getEntity().getUniqueId());
            if (!event.getKeepInventory()) event.getDrops().removeIf(this::suppressDeathDrop);
        }, EventPriority.LOWEST, false);
    }

    @Override public void onReload() {
        super.onReload();
        reloadScripts();
    }

    @Override public void onDisable() {
        live = false;
        reloadQueued = false;
        if (rootSubscription != null) rootSubscription.close();
        api.tasks().cancel(HOLD_TASK);
        held.clear();
        for (UUID player : casting.keySet()) stopTasks(player);
        casting.clear();
        cooldowns.clear();
        waiting.clear();
        shots.clear();
        mining.clear();
        droppedItems.clear();
        pearlTeleports.clear();
    }

    boolean suppressDeathDrop(ItemStack stack) {
        String id = api.items().getCustomItemId(stack);
        Definition definition = id == null ? null : definitions.get(id);
        return definition != null && !definition.deathDrop();
    }

    private void queueScriptReload() {
        if (!live || reloadQueued) return;
        reloadQueued = true;
        // The content-pack service may still be reconciling or rolling back the pack.
        api.tasks().nextTick(() -> {
            reloadQueued = false;
            if (live) reloadScripts();
        });
    }

    /** Re-read validated active packs and root items without a plugin restart. */
    public void reloadScripts() {
        Path data = api.getDataFolder().toPath();
        var service = api.contentPacks();
        if (service == null || service == dev.stemcraft.api.service.contentpack.ContentPackService.UNAVAILABLE) {
            reloadPacks(data.resolve("data-packs"), data.resolve("config.yml"), ignored -> true, false);
        } else {
            reloadPacks(data.resolve("data-packs"), data.resolve("config.yml"), pack -> {
                var info = service.find(pack.getFileName().toString());
                return info != null && info.enabled() && info.valid();
            }, true);
        }
    }

    void reloadPacks(Path root) {
        reloadPacks(root, null, ignored -> true, false);
    }

    void reloadPacks(Path root, Path rootConfig, Predicate<Path> active, boolean managedPacks) {
        Map<Path, Map<String, Definition>> next = new LinkedHashMap<>();
        if (rootConfig != null && Files.isRegularFile(rootConfig)) {
            try {
                next.put(rootConfig, compileFile(rootConfig.getParent(), rootConfig, readYaml(rootConfig)));
            } catch (IOException | InvalidConfigurationException error) {
                Map<String, Definition> previous = known.getOrDefault(rootConfig, Map.of());
                warnReload(rootConfig.getParent(), rootConfig, error.getMessage(), !previous.isEmpty());
                next.put(rootConfig, previous);
            }
        }
        try {
            for (Path pack : Files.isDirectory(root) ? paths(root, true) : List.<Path>of()) {
                if (!active.test(pack)) continue;
                Path descriptor = pack.resolve("config.yml");
                if (!Files.isRegularFile(descriptor)) continue;
                YamlConfiguration packYaml;
                try {
                    packYaml = readYaml(descriptor);
                } catch (IOException | InvalidConfigurationException error) {
                    // A broken descriptor can't tell us whether the rest of the pack is enabled.
                    known.forEach((file, values) -> { if (file.startsWith(pack)) next.put(file, values); });
                    warnReload(root, descriptor, error.getMessage(), !noPriorPack(pack));
                    continue;
                }
                if (!managedPacks && !packYaml.getBoolean("pack.enabled", true)) continue;
                next.put(descriptor, compileFile(root, descriptor, packYaml));
                Path config = pack.resolve("configs");
                if (!Files.isDirectory(config)) continue;
                for (Path file : paths(config, false)) {
                    try {
                        next.put(file, compileFile(root, file, readYaml(file)));
                    } catch (IOException | InvalidConfigurationException error) {
                        Map<String, Definition> previous = known.getOrDefault(file, Map.of());
                        warnReload(root, file, error.getMessage(), !previous.isEmpty());
                        next.put(file, previous);
                    }
                }
            }
        } catch (IOException error) {
            api.messages().warn("Item ScriptBlocks: could not read data packs; retained current scripts.", error);
            return;
        }
        Map<String, Definition> merged = new LinkedHashMap<>();
        Set<String> duplicates = new HashSet<>();
        next.forEach((file, values) -> values.forEach((id, definition) -> {
            if (merged.putIfAbsent(id, definition) != null && duplicates.add(id)) {
                api.messages().warn("Item ScriptBlocks: duplicate scripted item '" + id + "'; its action is disabled.");
            }
        }));
        duplicates.forEach(merged::remove);
        known = next;
        definitions = Map.copyOf(merged);
        waiting.values().removeIf(value -> definitions.get(value.running().item()) != value.running().definition());
        hasPassiveScripts = definitions.values().stream().anyMatch(Definition::passive);
        hasCarriedScripts = definitions.values().stream().anyMatch(d -> d.passive()
            && (d.scope() == HoldScope.CARRIED || d.events().containsKey(ItemScriptProgram.Trigger.WHILE_CARRIED)));
        needsFineHoldScan = definitions.values().stream().anyMatch(definition -> definition.events().entrySet().stream()
            .anyMatch(event -> event.getKey().repeats() && event.getValue().intervalTicks() % HOLD_SCAN_TICKS != 0));
        if (!hasPassiveScripts) held.clear();
        reportedRuntimeErrors.clear();
    }

    private boolean noPriorPack(Path pack) {
        return known.entrySet().stream().noneMatch(entry -> entry.getKey().startsWith(pack) && !entry.getValue().isEmpty());
    }

    private static List<Path> paths(Path root, boolean directories) throws IOException {
        try (Stream<Path> files = Files.list(root)) {
            return files.filter(path -> directories ? Files.isDirectory(path)
                : Files.isRegularFile(path) && path.getFileName().toString().endsWith(".yml")).sorted().toList();
        }
    }

    private static YamlConfiguration readYaml(Path file) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        return yaml;
    }

    private Map<String, Definition> compileFile(Path root, Path file, YamlConfiguration yaml) {
        ConfigurationSection items = yaml.getConfigurationSection("custom-items");
        Map<String, Definition> previous = known.getOrDefault(file, Map.of());
        Map<String, Definition> result = new LinkedHashMap<>();
        if (items == null) return result;
        for (String id : items.getKeys(false)) {
            ConfigurationSection item = items.getConfigurationSection(id);
            if (item == null || !(item.contains("scriptblocks") || item.contains("death-drop"))) continue;
            try {
                var old = previous.get(id);
                var source = scriptSource(item);
                result.put(id, old != null && source.equals(old.source()) ? old : compile(item, id));
            } catch (IllegalArgumentException error) {
                Definition old = previous.get(id);
                if (old != null) result.put(id, old);
                else if (Boolean.FALSE.equals(item.get("death-drop"))) result.put(id, new Definition(false, null, Map.of(), HoldScope.HELD, Map.of()));
                warnReload(root, file, error.getMessage(), old != null);
            }
        }
        return result;
    }

    private void warnReload(Path root, Path file, String message, boolean retained) {
        api.messages().warn("Item ScriptBlocks: " + root.relativize(file) + ": " + message
            + (retained ? " (kept the last working version)" : " (invalid script not activated)"));
    }

    /** Validate the saved native event list before replacing a working item script. */
    public static void validateScriptBlocks(Object source, String itemId) {
        ItemScriptProgram.compileEvents(source, itemId + ".scriptblocks");
    }

    private static Map<String, Object> scriptSource(ConfigurationSection item) {
        Map<String, Object> values = new LinkedHashMap<>();
        item.getValues(true).forEach((key, value) -> {
            if (!(value instanceof ConfigurationSection) && (key.equals("death-drop") || key.equals("scriptblocks")
                    || key.startsWith("item-use.") || key.startsWith("item-hold.") || key.equals("item-use")
                    || key.equals("item-hold"))) values.put(key, value);
        });
        return Map.copyOf(values);
    }

    static Definition compile(ConfigurationSection item, String id) {
        Object drops = item.get("death-drop", true);
        if (!(drops instanceof Boolean deathDrop)) throw new IllegalArgumentException(id + ".death-drop: expected true or false");
        var source = scriptSource(item);
        if (!item.contains("scriptblocks")) return new Definition(deathDrop, null, Map.of(), HoldScope.HELD, source);
        var events = ItemScriptProgram.compileEvents(item.get("scriptblocks"), id + ".scriptblocks");
        ConfigurationSection use = item.getConfigurationSection("item-use");
        if (use == null && item.contains("item-use"))
            throw new IllegalArgumentException(id + ".item-use: expected use settings");
        HoldScope scope = HoldScope.HELD;
        if (item.contains("item-hold")) {
            var hold = item.getConfigurationSection("item-hold");
            if (hold == null || !Set.of("scope").containsAll(hold.getKeys(false)))
                throw new IllegalArgumentException(id + ".item-hold: expected scope");
            Object configured = hold.get("scope", "held");
            if ("carried".equals(configured)) scope = HoldScope.CARRIED;
            else if (!"held".equals(configured))
                throw new IllegalArgumentException(id + ".item-hold.scope: expected held or carried");
        }
        Policy policy = new Policy(List.of(Pattern.compile(".*")), 0, 0, false, false, new Feedback(null, null, null));
        if (use != null) {
            String path = id + ".item-use";
            if (!Set.of("worlds", "warm-up-seconds", "cooldown-seconds", "cancel-on", "feedback").containsAll(use.getKeys(false))) {
                throw new IllegalArgumentException(path + ": unexpected setting");
            }
            List<String> worlds = use.contains("worlds") ? strings(use, "worlds", path) : List.of("*");
            if (worlds.isEmpty()) throw new IllegalArgumentException(path + ".worlds: at least one world required");
            List<Pattern> patterns = worlds.stream().map(rule -> {
                if (rule.startsWith("regex:")) return Pattern.compile(rule.substring(6));
                return Pattern.compile(String.join(".*", Arrays.stream(rule.split("\\*", -1)).map(Pattern::quote).toList()));
            }).toList();
            List<String> cancel = strings(use, "cancel-on", path);
            if (!Set.of("move", "damage").containsAll(cancel))
                throw new IllegalArgumentException(path + ".cancel-on: expected move or damage");
            policy = new Policy(patterns, seconds(use, "warm-up-seconds", path, 60),
                seconds(use, "cooldown-seconds", path, 86400), cancel.contains("move"), cancel.contains("damage"),
                feedback(use, path + ".feedback"));
        }
        return new Definition(deathDrop, policy, events, scope, source);
    }

    private static Feedback feedback(ConfigurationSection use, String path) {
        if (!use.contains("feedback")) return new Feedback(null, null, null);
        ConfigurationSection section = use.getConfigurationSection("feedback");
        if (section == null || !Set.of("cooldown-sound", "warm-up-sound", "warm-up-particle").containsAll(section.getKeys(false)))
            throw new IllegalArgumentException(path + ": expected cooldown-sound, warm-up-sound, or warm-up-particle");
        String cooldown = sound(section, "cooldown-sound", path);
        String warmUp = sound(section, "warm-up-sound", path);
        Object raw = section.get("warm-up-particle");
        Particle particle = null;
        if (raw != null) {
            try {
                if (!(raw instanceof String name)) throw new IllegalArgumentException();
                particle = Particle.valueOf(name.toUpperCase(Locale.ROOT));
                if (particle.getDataType() != Void.class) throw new IllegalArgumentException();
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(path + ".warm-up-particle: expected a particle that needs no extra data (e.g. END_ROD)");
            }
        }
        return new Feedback(cooldown, warmUp, particle);
    }

    private static String sound(ConfigurationSection section, String key, String path) {
        Object raw = section.get(key);
        if (raw == null) return null;
        if (raw instanceof String name) {
            NamespacedKey sound = NamespacedKey.fromString(name);
            if (sound != null) return sound.toString();
        }
        throw new IllegalArgumentException(path + "." + key + ": expected a sound ID (e.g. minecraft:block.note_block.bass)");
    }

    private static List<String> strings(ConfigurationSection use, String key, String path) {
        Object raw = use.get(key);
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> values) || values.stream().anyMatch(value -> !(value instanceof String text) || text.isBlank())) {
            throw new IllegalArgumentException(path + "." + key + ": expected a list of names");
        }
        return values.stream().map(String.class::cast).toList();
    }

    private static int seconds(ConfigurationSection use, String key, String path, int max) {
        Object raw = use.get(key, 0);
        if (!(raw instanceof Integer value) || value < 0 || value > max) {
            throw new IllegalArgumentException(path + "." + key + ": expected an integer between 0 and " + max);
        }
        return value;
    }

    void launch(Player player,Projectile projectile,ItemStack stack) {
        String id = api.items().getCustomItemId(stack);
        Definition definition = id == null ? null : definitions.get(id);
        if (definition == null || !definition.policy().allows(player.getWorld().getName())
            || !player.isOnline() || player.isDead()) return;
        var launch = definition.events().get(ItemScriptProgram.Trigger.PROJECTILE_LAUNCH);
        var impact = definition.events().get(ItemScriptProgram.Trigger.PROJECTILE_IMPACT);
        if (launch == null && impact == null || shots.containsKey(projectile.getUniqueId())) return;
        long now = nowMillis.getAsLong();
        shots.values().removeIf(shot -> shot.expiresAt() <= now);
        if (impact != null) {
            if (shots.size() >= MAX_TRACKED_PROJECTILES) shots.keySet().remove(shots.keySet().iterator().next());
            shots.put(projectile.getUniqueId(), new Shot(player.getUniqueId(),id,stack.clone(),now+PROJECTILE_LIFETIME_MS));
        }
        if (launch != null) execute(player,id,ItemScriptProgram.Trigger.PROJECTILE_LAUNCH,launch.program(),
            new ItemScriptProgram.GuardState(),0L,new ProjectileValue(stack,projectile.getLocation(),null,false));
    }

    void impact(ProjectileHitEvent event) {
        Projectile projectile=event.getEntity();
        Shot shot=shots.remove(projectile.getUniqueId());
        if (shot == null || shot.expiresAt() <= nowMillis.getAsLong()
            || !(projectile.getShooter() instanceof Player player) || !shot.player().equals(player.getUniqueId())
            || !player.isOnline() || player.isDead() || !player.getWorld().equals(projectile.getWorld())) return;
        var definition=definitions.get(shot.id());
        if (definition == null || !definition.policy().allows(player.getWorld().getName())) return;
        var program=definition.events().get(ItemScriptProgram.Trigger.PROJECTILE_IMPACT);
        if (program == null) return;
        execute(player,shot.id(),ItemScriptProgram.Trigger.PROJECTILE_IMPACT,program.program(),
            new ItemScriptProgram.GuardState(),0L,new ProjectileValue(shot.item(),projectile.getLocation(),event.getHitBlock(),
                projectile instanceof EnderPearl));
    }

    void replacePearlTeleport(PlayerTeleportEvent event) {
        if (event.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL || event.getTo() == null) return;
        var marker=pearlTeleports.get(event.getPlayer().getUniqueId());
        if (marker == null || marker.expiresAt() <= nowMillis.getAsLong()) return;
        Location to=event.getTo();
        if (marker.impact().getWorld().equals(to.getWorld()) && marker.impact().distanceSquared(to) <= 9D) {
            pearlTeleports.remove(event.getPlayer().getUniqueId());
            event.setCancelled(true);
        }
    }

    static void pull(Player player,RulePositions.Point point,double speed) {
        if (player.isInsideVehicle() || player.isGliding() || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) return;
        var world=player.getWorld();
        if (point.world() != null && !world.getUID().equals(point.world())) return;
        Location start=player.getEyeLocation();
        var vector=new org.bukkit.util.Vector(point.x()-start.getX(),point.y()-start.getY(),point.z()-start.getZ());
        double distance=vector.length();
        if (!Double.isFinite(distance) || distance < .25 || distance > 32) return;
        var direction=vector.multiply(1/distance);
        double reach=Math.min(distance,4);
        for (double step=.5;step<reach+.5;step+=.5) {
            var sample=start.clone().add(direction.clone().multiply(Math.min(step,reach)));
            if (!world.isChunkLoaded(sample.getBlockX() >> 4,sample.getBlockZ() >> 4)) return;
        }
        var block=world.rayTraceBlocks(start,direction,reach,FluidCollisionMode.NEVER,true);
        if (block != null) reach=Math.min(reach,block.getHitPosition().distance(start.toVector())-.65);
        if (reach < .25) return;
        player.setVelocity(direction.multiply(Math.min(Math.clamp(speed,.1,1.5),reach*.35)));
    }

    void snapshotMiningTool(BlockBreakEvent event) {
        if (dev.stemcraft.service.rules.WorkshopFloor.isBreakCheck(event)) return;
        if (!event.isDropItems()) return;
        Player player=event.getPlayer();
        if (player.getGameMode() != org.bukkit.GameMode.SURVIVAL) return;
        ItemStack tool=player.getInventory().getItemInMainHand();
        String id=api.items().getCustomItemId(tool);
        var definition=id == null ? null : definitions.get(id);
        if (definition == null || !definition.events().containsKey(ItemScriptProgram.Trigger.BLOCK_DROPS)) return;
        int tick=Bukkit.getCurrentTick();
        mining.entrySet().removeIf(entry -> entry.getValue().tick() != tick);
        if (mining.size() >= MAX_TRACKED_PROJECTILES) return;
        mining.put(MiningKey.of(player,event.getBlock().getLocation()),new MiningValue(id,tool.clone(),tick));
    }

    void miningDrops(BlockDropItemEvent event) {
        Player player=event.getPlayer();
        Location at=event.getBlockState().getLocation();
        MiningValue tool=mining.remove(MiningKey.of(player,at));
        if (tool == null || tool.tick() != Bukkit.getCurrentTick() || event.isCancelled()) return;
        var definition=definitions.get(tool.id());
        if (definition == null || !definition.policy().allows(player.getWorld().getName())) return;
        var program=definition.events().get(ItemScriptProgram.Trigger.BLOCK_DROPS);
        if (program == null) return;
        var drops=new DropValue(event,tool.tool(),new java.util.ArrayList<>());
        execute(player,tool.id(),ItemScriptProgram.Trigger.BLOCK_DROPS,program.program(),new ItemScriptProgram.GuardState(),
            0L,null,drops);
        if (drops.staged().isEmpty()) return;
        // Paper's event list supports removals but not new entities. Spawn additional
        // stacks only once the final cancellation result is known.
        api.tasks().nextTick(() -> {
            if (event.isCancelled() || !at.getWorld().isChunkLoaded(at.getBlockX() >> 4,at.getBlockZ() >> 4)) return;
            for (ItemStack stack : drops.staged())
                at.getWorld().dropItemNaturally(at.clone().add(.5,.5,.5),stack);
        });
    }

    void trackDroppedItem(PlayerDropItemEvent event) {
        if (event.isCancelled() || droppedItems.size() >= 512) return;
        var entity=event.getItemDrop();
        var stack=entity.getItemStack();
        String id=api.items().getCustomItemId(stack);
        var definition=id == null ? null : definitions.get(id);
        if (definition == null || !definition.events().containsKey(ItemScriptProgram.Trigger.DROPPED_SETTLED)) return;
        droppedItems.put(entity.getUniqueId(),
            new DroppedValue(id,event.getPlayer().getUniqueId(),entity,stack.getAmount(),nowMillis.getAsLong()+30_000L));
    }

    private void tickDroppedItems() {
        if (droppedItems.isEmpty()) return;
        long now=nowMillis.getAsLong();
        for (DroppedValue value : List.copyOf(droppedItems.values())) {
            var entity=value.entity();
            var stack=entity.getItemStack();
            if (now >= value.deadline() || !entity.isValid() || entity.isDead()
                || stack.getAmount() != value.amount() || !value.id().equals(api.items().getCustomItemId(stack))) {
                droppedItems.remove(entity.getUniqueId());
                continue;
            }
            if (!entity.isOnGround() || entity.getVelocity().lengthSquared() > .025) continue;
            droppedItems.remove(entity.getUniqueId());
            Player player=Bukkit.getPlayer(value.owner());
            var definition=definitions.get(value.id());
            if (player == null || !player.isOnline() || !player.getWorld().equals(entity.getWorld())
                || definition == null || !definition.policy().allows(entity.getWorld().getName())) continue;
            var program=definition.events().get(ItemScriptProgram.Trigger.DROPPED_SETTLED);
            if (program != null) execute(player,value.id(),ItemScriptProgram.Trigger.DROPPED_SETTLED,program.program(),
                new ItemScriptProgram.GuardState(),0L,null,null,value);
        }
    }

    static boolean moveDroppedItem(Item entity,RulePositions.Point point) {
        if (!entity.isValid() || entity.isDead()) return false;
        var world=entity.getWorld();
        if (point.world() != null && !point.world().equals(world.getUID())) return false;
        var at = new Location(world,point.x(),point.y(),point.z());
        if (at.getY() < world.getMinHeight() || at.getY() >= world.getMaxHeight()
            || !world.isChunkLoaded(at.getBlockX() >> 4,at.getBlockZ() >> 4)
            || at.distanceSquared(entity.getLocation()) > 16L*16L || !world.getWorldBorder().isInside(at)
            || !at.getBlock().isPassable()) return false;
        return entity.teleport(at);
    }

    private void interact(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        if (action == Action.RIGHT_CLICK_BLOCK && event.useItemInHand() == Event.Result.DENY) return;
        if (beginUse(event.getPlayer(), event.getItem())) {
            event.setUseItemInHand(Event.Result.DENY);
            event.setUseInteractedBlock(Event.Result.DENY);
        }
    }

    boolean beginUse(Player player, ItemStack hand) {
        String id = api.items().getCustomItemId(hand);
        if (id == null) return false;
        Definition definition = definitions.get(id);
        if (definition == null || definition.program() == null) return false;
        if (!definition.policy().allows(player.getWorld().getName())) {
            api.messages().error(player, "This item can’t be used in this world.");
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (casting.containsKey(uuid) || waiting.containsKey(uuid)) return true;
        long now = nowMillis.getAsLong();
        cooldowns.values().removeIf(state -> state.expiresAt() <= now);
        Cooldown key = new Cooldown(uuid, id);
        CooldownState state = cooldowns.get(key);
        if (state != null) {
            if (now >= state.nextFeedbackAt()) {
                long remaining = state.expiresAt() - now;
                api.messages().warn(player, "Wait " + ((remaining + 999) / 1000) + " seconds before using this item again.");
                playFeedbackSound(player, definition.policy().feedback().cooldownSound(), 0.85f);
                cooldowns.put(key, new CooldownState(state.expiresAt(), now + COOLDOWN_FEEDBACK_INTERVAL_MS));
            }
            return true;
        }
        Running running = new Running(id, definition);
        if (definition.policy().warmUp() == 0) {
            run(player, running);
        } else {
            casting.put(uuid, running);
            api.messages().info(player, "Using " + api.items().getItemName(hand) + "…");
            Feedback feedback = definition.policy().feedback();
            playFeedbackSound(player, feedback.warmUpSound(), 1.1f);
            if (feedback.warmUpParticle() != null) {
                warmUpParticles(player, feedback.warmUpParticle());
                api.tasks().repeating(effectTaskId(uuid), 10L, 10L, () -> {
                    if (casting.get(uuid) != running) return;
                    if (!canFinish(player, running)) cancel(player, false);
                    else warmUpParticles(player, feedback.warmUpParticle());
                });
            }
            api.tasks().runOnceDelay(taskId(uuid), definition.policy().warmUp() * 20L, () -> {
                if (casting.get(uuid) != running) return;
                casting.remove(uuid);
                if (feedback.warmUpParticle() != null) api.tasks().cancel(effectTaskId(uuid));
                if (player.isOnline()) run(player, running);
            });
        }
        return true;
    }

    private void cancel(Player player, boolean tell) {
        UUID uuid = player.getUniqueId();
        if (casting.remove(uuid) == null) return;
        stopTasks(uuid);
        if (tell) api.messages().warn(player, "Item use cancelled.");
    }

    private void stopTasks(UUID uuid) {
        api.tasks().cancel(taskId(uuid));
        api.tasks().cancel(effectTaskId(uuid));
    }

    private static void playFeedbackSound(Player player, String sound, float pitch) {
        if (sound != null) player.playSound(player.getLocation(), sound, SoundCategory.PLAYERS, 0.65f, pitch);
    }

    private static void warmUpParticles(Player player, Particle particle) {
        player.spawnParticle(particle, player.getLocation().add(0, 0.9, 0), 6, 0.35, 0.4, 0.35, 0.01);
    }

    private static String taskId(UUID uuid) { return "item-scriptblocks:use:" + uuid; }
    private static String effectTaskId(UUID uuid) { return "item-scriptblocks:effect:" + uuid; }

    private boolean canFinish(Player player, Running running) {
        return player.isOnline() && !player.isDead() && definitions.get(running.item()) == running.definition()
            && running.item().equals(api.items().getCustomItemId(player.getInventory().getItemInMainHand()))
            && running.definition().policy().allows(player.getWorld().getName());
    }

    private void tickHeld() {
        ++holdingTick;
        tickWaiting();
        boolean regularScan = holdingTick % HOLD_SCAN_TICKS == 0;
        if (regularScan) tickDroppedItems();
        if (!hasPassiveScripts || !regularScan && !needsFineHoldScan) return;
        for (Player player : Bukkit.getOnlinePlayers()) advanceHeld(player, holdingTick);
    }

    private void tickWaiting() {
        if (waiting.isEmpty()) return;
        for (UUID uuid : List.copyOf(waiting.keySet())) {
            Waiting wait = waiting.get(uuid);
            if (wait == null) continue;
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !canFinish(player, wait.running()) || !wait.world().equals(player.getWorld().getUID())) {
                waiting.remove(uuid, wait);
            } else if (holdingTick >= wait.due() && waiting.remove(uuid, wait)) {
                wait.resume().run();
            }
        }
    }

    void advanceHeld(Player player, long tick) {
        UUID uuid = player.getUniqueId();
        if (!hasPassiveScripts || !player.isOnline() || player.isDead()) {
            held.remove(uuid);
            return;
        }
        var inventory = player.getInventory();
        // Record every matching custom ID once, regardless of stack size or number of slots.
        Map<String, Boolean> present = new LinkedHashMap<>();
        addHeldId(present, inventory.getItemInMainHand(), true);
        addHeldId(present, inventory.getItemInOffHand(), true);
        if (hasCarriedScripts) {
            for (ItemStack stack : inventory.getStorageContents()) addHeldId(present, stack, false);
        }
        if (present.isEmpty()) {
            held.remove(uuid);
            return;
        }
        Map<HeldKey, HeldState> states = held.computeIfAbsent(uuid, ignored -> new HashMap<>());
        Set<HeldKey> active = new HashSet<>();
        String world = player.getWorld().getName();
        for (var presentItem : present.entrySet()) {
            String id = presentItem.getKey();
            var definition = definitions.get(id);
            if (!definition.policy().allows(world)) continue;
            for (var trigger : ItemScriptProgram.Trigger.values()) {
                if (trigger == ItemScriptProgram.Trigger.USE || trigger == ItemScriptProgram.Trigger.PROJECTILE_LAUNCH
                    || trigger == ItemScriptProgram.Trigger.PROJECTILE_IMPACT || trigger == ItemScriptProgram.Trigger.BLOCK_DROPS
                    || trigger == ItemScriptProgram.Trigger.DROPPED_SETTLED
                    || (!presentItem.getValue() && !definition.carried(trigger)))
                    continue;
                var event = definition.events().get(trigger);
                if (event == null) continue;
                var key = new HeldKey(id, trigger);
                active.add(key);
                var state = states.get(key);
                boolean fresh = state == null || state.definition() != definition;
                if (fresh || tick >= state.nextTick()) {
                    var guards = fresh ? new ItemScriptProgram.GuardState() : state.guards();
                    long next = trigger.repeats() ? tick + event.intervalTicks() : Long.MAX_VALUE;
                    states.put(key, new HeldState(definition, next, guards));
                    execute(player, id, trigger, event.program(), guards, tick);
                }
            }
        }
        states.keySet().retainAll(active);
        if (states.isEmpty()) held.remove(uuid);
    }

    private void addHeldId(Map<String, Boolean> present, ItemStack stack, boolean hand) {
        if (stack == null || stack.isEmpty()) return;
        String id = api.items().getCustomItemId(stack);
        if (id == null) return;
        var definition = definitions.get(id);
        if (definition != null && definition.passive()) present.putIfAbsent(id, hand);
    }

    private void run(Player player, Running running) {
        if (!canFinish(player, running)) return;
        execute(player, running.item(), ItemScriptProgram.Trigger.USE, running.definition().program(),
            new ItemScriptProgram.GuardState(), 0L);
    }

    private void reportScriptFailure(Player player, String id, ItemScriptProgram.ScriptFailure error) {
        if (reportedRuntimeErrors.add(id + ":" + error.getMessage())) {
            api.messages().warn("Item ScriptBlocks: " + id + " failed at " + error.getMessage(), error.getCause());
            api.messages().error(player, "That item action couldn’t finish.");
        }
    }

    private boolean execute(Player player, String id, ItemScriptProgram.Trigger trigger, ItemScriptProgram program, ItemScriptProgram.GuardState guards,
                            long tick) {
        return execute(player,id,trigger,program,guards,tick,null);
    }

    private boolean execute(Player player,String id,ItemScriptProgram.Trigger trigger,ItemScriptProgram program,
                            ItemScriptProgram.GuardState guards,long tick,ProjectileValue eventValue) {
        return execute(player,id,trigger,program,guards,tick,eventValue,null);
    }

    private boolean execute(Player player,String id,ItemScriptProgram.Trigger trigger,ItemScriptProgram program,
                            ItemScriptProgram.GuardState guards,long tick,ProjectileValue eventValue,DropValue dropValue) {
        return execute(player,id,trigger,program,guards,tick,eventValue,dropValue,null);
    }

    private boolean execute(Player player,String id,ItemScriptProgram.Trigger trigger,ItemScriptProgram program,
                            ItemScriptProgram.GuardState guards,long tick,ProjectileValue eventValue,DropValue dropValue,DroppedValue dropped) {
        class RuntimeContext implements ItemScriptProgram.Context {
            private final Definition useDefinition = trigger == ItemScriptProgram.Trigger.USE ? definitions.get(id) : null;
            private final UUID startWorld = player.getWorld().getUID();
            private boolean teleported;

            @Override public void defer(int ticks, Runnable resume) {
                if (useDefinition == null) throw new IllegalStateException("Wait can only run when the item is used.");
                var running = new Running(id, useDefinition);
                if (!live || !canFinish(player, running) || !startWorld.equals(player.getWorld().getUID())) return;
                waiting.put(player.getUniqueId(), new Waiting(holdingTick + ticks, running, startWorld, () -> {
                    try {
                        resume.run();
                    } catch (ItemScriptProgram.ScriptFailure error) {
                        reportScriptFailure(player, id, error);
                    }
                }));
            }
            @Override public Location respawnPoint() { return validBedLanding(player); }
            @Override public Location playerLocation() { return player.getLocation(); }
            @Override public Location eventLocation() {
                if (dropped != null) return dropped.entity().getLocation();
                return dropValue != null ? dropValue.event().getBlockState().getLocation()
                    : eventValue == null ? null : eventValue.location();
            }
            @Override public Block impactBlock() { return dropValue != null ? dropValue.event().getBlock()
                : eventValue == null ? null : eventValue.block(); }
            @Override public Material eventBlockMaterial() {
                return dropValue == null ? ItemScriptProgram.Context.super.eventBlockMaterial() : dropValue.event().getBlockState().getType();
            }
            @Override public ItemStack projectileItem() {
                if (dropped != null) return dropped.entity().getItemStack();
                return dropValue != null ? dropValue.tool()
                : eventValue == null ? null : eventValue.item(); }
            @Override public void moveDropped(RulePositions.Point point) {
                if (dropped != null) moveDroppedItem(dropped.entity(),point);
            }
            @Override public void clearDrops() {
                if (dropValue == null) return;
                dropValue.event().getItems().clear();
                dropValue.staged().clear();
            }
            @Override public void changeDropMaterial(Material from,Material to) {
                if (dropValue == null || from == to) return;
                for (Item entity : dropValue.event().getItems()) {
                    var old=entity.getItemStack();
                    if (old.getType() != from) continue;
                    var replacement=new ItemStack(to);
                    int count=Math.min(old.getAmount(),replacement.getMaxStackSize());
                    replacement.setAmount(count);
                    entity.setItemStack(replacement);
                    for (int remaining=old.getAmount()-count;remaining>0 && dropValue.staged().size() < 8;
                         remaining-=replacement.getMaxStackSize())
                        writeDrop(to,remaining,false);
                }
            }
            @Override public void writeDrop(Material material,int amount,boolean replace) {
                if (dropValue == null) return;
                var stack = new ItemStack(material);
                stack.setAmount(Math.min(stack.getMaxStackSize(),amount));
                if (replace) {
                    dropValue.staged().clear();
                    var items=dropValue.event().getItems();
                    if (!items.isEmpty()) {
                        items.getFirst().setItemStack(stack);
                        items.subList(1,items.size()).clear();
                        return;
                    }
                }
                if (dropValue.staged().size() < 8) dropValue.staged().add(stack);
            }
            @Override public void pull(RulePositions.Point point,double speed) {
                if (eventValue != null && eventValue.pearl()) {
                    long now=nowMillis.getAsLong();
                    pearlTeleports.values().removeIf(marker -> marker.expiresAt() <= now);
                    pearlTeleports.put(player.getUniqueId(),new PearlTeleport(eventValue.location(),now+400L));
                }
                ItemScriptBlocksFeature.pull(player,point,speed);
            }
            @Override public boolean teleport(Location location) {
                boolean success = player.teleport(location, PlayerTeleportEvent.TeleportCause.PLUGIN);
                if (success && !teleported && useDefinition != null && useDefinition.policy().cooldown() > 0) {
                    cooldowns.put(new Cooldown(player.getUniqueId(), id),
                        new CooldownState(nowMillis.getAsLong() + useDefinition.policy().cooldown() * 1000L, 0L));
                }
                teleported |= success;
                return success;
            }
            @Override public void tell(ItemScriptProgram.MessageType type, String message) { send(player,type,message); }
            @Override public org.bukkit.World loadedWorld(String name) {
                return dev.stemcraft.service.rules.RuleWorlds.loaded(name);
            }
            @Override public List<org.bukkit.World> loadedWorlds() {
                return Bukkit.getWorlds().stream().sorted(java.util.Comparator.comparing(org.bukkit.World::getName)).toList();
            }
            @Override public org.bukkit.entity.Player player() { return player; }
            @Override public Player onlinePlayer(String name) { return Bukkit.getPlayerExact(name); }
            @Override public List<Player> nearbyPlayers(dev.stemcraft.service.rules.RulePositions.Point point,
                                                         int radius,boolean excludeOwner) {
                if (point == null || (point.world() != null && !point.world().equals(player.getWorld().getUID()))) return List.of();
                var at = new Location(player.getWorld(),point.x(),point.y(),point.z());
                if (at.distanceSquared(player.getLocation()) > 32 * 32) return List.of();
                return at.getNearbyPlayers(radius).stream().filter(other ->
                    (!excludeOwner || !other.equals(player)) && other.isOnline() && !other.isDead()
                    && other.getGameMode() != org.bukkit.GameMode.SPECTATOR
                    && other.getLocation().distanceSquared(at) <= radius * radius).limit(24).toList();
            }
            @Override public org.bukkit.entity.Entity spawnMobResult(String mob, dev.stemcraft.service.rules.RulePositions.Point point) {
                return dev.stemcraft.service.rules.RuleMobSpawns.spawn(player,mob,point);
            }
            @Override public double heldAmount(boolean offHand) {
                var hands = player.getInventory();
                return (offHand ? hands.getItemInOffHand() : hands.getItemInMainHand()).getAmount();
            }
            @Override public String playerName() { return player.getName(); }
            @Override public List<String> onlinePlayers() {
                return org.bukkit.Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
            }
            @Override public void tellPlayers(ItemScriptProgram.MessageType type, String message, Set<String> names) {
                if (names.isEmpty()) return;
                var recipients = names.stream().map(name -> name.toLowerCase(java.util.Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
                for (Player online : org.bukkit.Bukkit.getOnlinePlayers())
                    if (recipients.contains(online.getName().toLowerCase(java.util.Locale.ROOT))) send(online,type,message);
            }
            private void send(Player to, ItemScriptProgram.MessageType type, String message) {
                switch (type) {
                    case INFO -> api.messages().info(to, message);
                    case SUCCESS -> api.messages().success(to, message);
                    case WARNING -> api.messages().warn(to, message);
                    case ERROR -> api.messages().error(to, message);
                }
            }
            @Override public void extension(String action, Map<String,Object> args) {
                var values=new LinkedHashMap<String,Object>(Map.of("player",player));
                if (eventLocation() != null) values.put("location",eventLocation());
                if (projectileItem() != null) values.put("tool",projectileItem().clone());
                if (impactBlock() != null) values.put("block",impactBlock());
                api.rules().scriptBlocks().execute(action,
                    new ScriptEvent(ItemUseScriptEditor.context(id),trigger.id,Map.copyOf(values)),args);
            }
            @Override public void effect(PotionEffectType effect, int durationTicks, int amplifier) {
                player.addPotionEffect(new PotionEffect(effect, durationTicks, amplifier, true, false));
            }
        }
        RuntimeContext context = new RuntimeContext();
        try {
            program.run(context, guards, tick);
        } catch (ItemScriptProgram.ScriptFailure error) {
            reportScriptFailure(player, id, error);
            return false;
        }
        return context.teleported;
    }

    static Location validBedLanding(Player player) {
        // STEMCraft's world manager activates the world's independent respawn record on entry.
        // The raw location must still be an actual bed; vanilla/Paper computes the safe landing.
        Location raw = player.getRespawnLocation(false);
        if (raw == null || !player.getWorld().equals(raw.getWorld()) || !(raw.getBlock().getBlockData() instanceof Bed)) {
            return null;
        }
        Location safe = player.getRespawnLocation();
        return safe != null && player.getWorld().equals(safe.getWorld()) ? safe : null;
    }
}
