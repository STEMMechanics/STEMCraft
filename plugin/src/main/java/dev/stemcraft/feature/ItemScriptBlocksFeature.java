package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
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
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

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
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class ItemScriptBlocksFeature extends BaseFeature {
    private static final long COOLDOWN_FEEDBACK_INTERVAL_MS = 2_000L;
    record Feedback(String cooldownSound, String warmUpSound, Particle warmUpParticle) { }

    record Policy(List<Pattern> worlds, int warmUp, int cooldown, boolean move, boolean damage, Feedback feedback) {
        boolean allows(String world) { return worlds.stream().anyMatch(pattern -> pattern.matcher(world).matches()); }
    }

    record Definition(boolean deathDrop, Policy policy, ItemScriptProgram program) { }
    private record Running(String item, Definition definition) { }
    private record Cooldown(UUID player, String item) { }
    private record CooldownState(long expiresAt, long nextFeedbackAt) { }

    private Map<Path, Map<String, Definition>> known = Map.of();
    private Map<String, Definition> definitions = Map.of();
    private final Map<UUID, Running> casting = new HashMap<>();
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
        reloadPacks();
        api.events().register(PlayerInteractEvent.class, this::interact, EventPriority.HIGH, false);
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
        api.events().register(PlayerChangedWorldEvent.class, event -> cancel(event.getPlayer(), false));
        api.events().register(PlayerQuitEvent.class, event -> cancel(event.getPlayer(), false));
        // Run before the graves feature reads the vanilla death-drop list.
        api.events().register(PlayerDeathEvent.class, event -> {
            cancel(event.getEntity(), false);
            if (!event.getKeepInventory()) event.getDrops().removeIf(this::suppressDeathDrop);
        }, EventPriority.LOWEST, false);
    }

    @Override public void onReload() {
        super.onReload();
        reloadPacks();
    }

    @Override public void onDisable() {
        for (UUID player : casting.keySet()) stopTasks(player);
        casting.clear();
        cooldowns.clear();
    }

    boolean suppressDeathDrop(ItemStack stack) {
        String id = api.items().getCustomItemId(stack);
        Definition definition = id == null ? null : definitions.get(id);
        return definition != null && !definition.deathDrop();
    }

    private void reloadPacks() {
        reloadPacks(api.getDataFolder().toPath().resolve("data-packs"));
    }

    void reloadPacks(Path root) {
        if (!Files.isDirectory(root)) {
            known = Map.of();
            definitions = Map.of();
            return;
        }
        Map<Path, Map<String, Definition>> next = new LinkedHashMap<>();
        try {
            for (Path pack : paths(root, true)) {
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
                if (!packYaml.getBoolean("pack.enabled", true)) continue;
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
                result.put(id, compile(item, id));
            } catch (IllegalArgumentException error) {
                Definition old = previous.get(id);
                if (old != null) result.put(id, old);
                else if (Boolean.FALSE.equals(item.get("death-drop"))) result.put(id, new Definition(false, null, null));
                warnReload(root, file, error.getMessage(), old != null);
            }
        }
        return result;
    }

    private void warnReload(Path root, Path file, String message, boolean retained) {
        api.messages().warn("Item ScriptBlocks: " + root.relativize(file) + ": " + message
            + (retained ? " (kept the last working version)" : " (invalid script not activated)"));
    }

    static Definition compile(ConfigurationSection item, String id) {
        Object drops = item.get("death-drop", true);
        if (!(drops instanceof Boolean deathDrop)) throw new IllegalArgumentException(id + ".death-drop: expected true or false");
        if (!item.contains("scriptblocks")) return new Definition(deathDrop, null, null);
        ConfigurationSection use = item.getConfigurationSection("item-use");
        if (use == null) throw new IllegalArgumentException(id + ".item-use: expected use settings and worlds");
        String path = id + ".item-use";
        if (!Set.of("worlds", "warm-up-seconds", "cooldown-seconds", "cancel-on", "feedback").containsAll(use.getKeys(false))) {
            throw new IllegalArgumentException(path + ": unexpected setting");
        }
        List<String> worlds = strings(use, "worlds", path);
        if (worlds.isEmpty()) throw new IllegalArgumentException(path + ".worlds: at least one world required");
        List<Pattern> patterns = worlds.stream().map(rule -> {
            if (rule.startsWith("regex:")) return Pattern.compile(rule.substring(6));
            return Pattern.compile(String.join(".*", Arrays.stream(rule.split("\\*", -1)).map(Pattern::quote).toList()));
        }).toList();
        List<String> cancel = strings(use, "cancel-on", path);
        if (!Set.of("move", "damage").containsAll(cancel)) {
            throw new IllegalArgumentException(path + ".cancel-on: expected move or damage");
        }
        Policy policy = new Policy(patterns, seconds(use, "warm-up-seconds", path, 60),
            seconds(use, "cooldown-seconds", path, 86400), cancel.contains("move"), cancel.contains("damage"),
            feedback(use, path + ".feedback"));
        return new Definition(deathDrop, policy, ItemScriptProgram.compile(item.get("scriptblocks"), id + ".scriptblocks"));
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
        if (casting.containsKey(uuid)) return true;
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

    private void run(Player player, Running running) {
        if (!canFinish(player, running)) return;
        Definition definition = running.definition();
        class RuntimeContext implements ItemScriptProgram.Context {
            private boolean teleported;
            @Override public Location respawnPoint() { return validBedLanding(player); }
            @Override public boolean teleport(Location location) {
                boolean success = player.teleport(location, PlayerTeleportEvent.TeleportCause.PLUGIN);
                teleported |= success;
                return success;
            }
            @Override public void tell(ItemScriptProgram.MessageType type, String message) {
                switch (type) {
                    case INFO -> api.messages().info(player, message);
                    case SUCCESS -> api.messages().success(player, message);
                    case WARNING -> api.messages().warn(player, message);
                    case ERROR -> api.messages().error(player, message);
                }
            }
        }
        RuntimeContext context = new RuntimeContext();
        try {
            definition.program().run(context);
        } catch (ItemScriptProgram.ScriptFailure error) {
            if (reportedRuntimeErrors.add(running.item() + ":" + error.getMessage())) {
                api.messages().warn("Item ScriptBlocks: " + running.item() + " failed at " + error.getMessage(), error.getCause());
            }
            api.messages().error(player, "That item action couldn’t finish.");
            return;
        }
        if (context.teleported && definition.policy().cooldown() > 0) {
            cooldowns.put(new Cooldown(player.getUniqueId(), running.item()),
                new CooldownState(nowMillis.getAsLong() + definition.policy().cooldown() * 1000L, 0L));
        }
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
