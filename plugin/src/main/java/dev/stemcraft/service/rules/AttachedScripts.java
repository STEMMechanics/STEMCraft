package dev.stemcraft.service.rules;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.RuleBlock;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.potion.PotionEffect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/** Immediate ScriptBlocks attached to a held item, equipment slot, or one custom mob definition. */
public final class AttachedScripts {
    public static final String ACTION = "rule-attachment";
    private static final String ROOT = "attached-events";
    private static final String ATTACH = "ATTACH";
    private static final Set<String> BODY = Set.of(RuleVariables.SET, RuleVariables.UNSET, "if-expression", "heal", "say", "deal-damage", "cancel-hit",
        "set-player-list", "for-each-player", "add-player-to-list", "remove-player-from-list",
        "tell", "repeat-times", "give-effect", "set-stack-amount", "clear-list", "plant-flower", "set-player-air", "set-player-food", RulePlayerFire.ACTION);
    private static final ThreadLocal<Boolean> RUNNING = ThreadLocal.withInitial(() -> false);

    public enum Hat {
        SWORD_HIT("sword-hit", "When a player hits with this sword", "Target", true),
        SWORD_DAMAGED("sword-damaged", "When a player deals damage with this sword", "Target", true),
        SHIELD_HIT("shield-hit", "When a player is hit while holding this shield", "Attacker", true),
        SHIELD_BLOCK("shield-block", "When a player blocks a hit with this shield", "Attacker", true),
        ARMOUR_WALK("armour-walk", "When a player walks wearing this armour", null, false),
        ARMOUR_WORN("armour-worn", "Every second while a player wears this armour", null, false),
        ARMOUR_HURT("armour-hurt", "When a player takes damage wearing this armour", "Attacker", true),
        ARMOUR_FIRE("armour-fire", "When a player takes fire damage wearing this armour", "Attacker", true),
        MOB_SPAWN("mob-spawn", "when this mob spawns", null, false),
        MOB_ATTACK("mob-attack", "when this mob hits something", "Target", true),
        MOB_HURT("mob-hurt", "when this mob takes damage", "Attacker", true),
        MOB_SHOT("mob-shot-projectile", "When this mob shoots", null, false),
        MOB_TICK("mob-tick", "Every second while this mob is loaded", null, false),
        MOB_DEATH("mob-death", "when this mob dies", null, false);
        final String id, label, entityLabel;
        final boolean damage;
        Hat(String id, String label, String entityLabel, boolean damage) {
            this.id = id; this.label = label; this.entityLabel = entityLabel; this.damage = damage;
        }
    }

    public enum Profile {
        SWORD("on-hit", List.of(Hat.SWORD_HIT, Hat.SWORD_DAMAGED)),
        ARMOUR("on-hurt", List.of(Hat.ARMOUR_HURT, Hat.ARMOUR_WORN, Hat.ARMOUR_FIRE, Hat.ARMOUR_WALK)),
        SHIELD("on-shield-block", List.of(Hat.SHIELD_HIT,Hat.SHIELD_BLOCK)),
        MOB("", List.of(Hat.MOB_SPAWN, Hat.MOB_ATTACK, Hat.MOB_HURT, Hat.MOB_SHOT, Hat.MOB_TICK, Hat.MOB_DEATH));
        final String trigger;
        final List<Hat> hats;
        Profile(String trigger, List<Hat> hats) { this.trigger = trigger; this.hats = hats; }
        public static Profile forTrigger(String trigger) {
            return "on-hit".equals(trigger) ? SWORD : "on-hurt".equals(trigger) ? ARMOUR : "on-shield-block".equals(trigger) ? SHIELD : null;
        }
    }

    private AttachedScripts() {}

    public static boolean running() { return RUNNING.get(); }

    public static Profile gearProfile(Material material) {
        if (material == null) return null;
        String id = material.name();
        if (id.endsWith("_SWORD")) return Profile.SWORD;
        if (material == Material.SHIELD) return Profile.SHIELD;
        if (id.matches(".*_(HELMET|CHESTPLATE|LEGGINGS|BOOTS)") || id.equals("TURTLE_HELMET")) return Profile.ARMOUR;
        return null;
    }

    public static String[] materials(Profile profile) {
        return java.util.Arrays.stream(Material.values()).filter(m -> gearProfile(m) == profile)
            .map(Material::name).toArray(String[]::new);
    }

    public record TimedHat(int period, List<RuleBlock> blocks) {
        private boolean due(long elapsed) { return elapsed > 0 && elapsed % period == 0; }
        private boolean crossed(long previous,long elapsed) { return elapsed / period > previous / period; }
    }

    public record Program(Map<Hat, List<RuleBlock>> hats, List<TimedHat> armourTimers, List<TimedHat> mobTimers) {
        public Program {
            hats = Map.copyOf(hats);
            armourTimers = List.copyOf(armourTimers);
            mobTimers = List.copyOf(mobTimers);
        }

        public boolean armourDue(long elapsed) {
            return armourTimers.stream().anyMatch(timer -> timer.due(elapsed));
        }

        public void tickArmour(Player player, long elapsed) {
            tickArmour(player,elapsed,null);
        }

        public void tickArmour(Player player, long elapsed, java.util.function.Function<Object,RuleWait.Delay> delays) {
            armourTimers.forEach(timer -> {
                if (!timer.due(elapsed)) return;
                var delay = delays == null ? null : delays.apply(timer);
                if (delays == null || delay != null)
                    runBlocks(Hat.ARMOUR_WORN,timer.blocks(),player,null,player,null,null,null,null,new RuleVariables(),delay);
            });
        }
        public boolean mobDue(long previous,long elapsed) {
            return mobTimers.stream().anyMatch(timer -> timer.crossed(previous,elapsed));
        }

        public void tickMob(LivingEntity mob,long previous,long elapsed,RuleVariables variables) {
            mobTimers.forEach(timer -> {
                if (timer.crossed(previous,elapsed))
                    runBlocks(Hat.MOB_TICK,timer.blocks(),mob,null,null,null,null,null,null,variables,null);
            });
        }

        public boolean has(Hat hat) { return !hats.getOrDefault(hat, List.of()).isEmpty(); }
        public void run(Hat hat, LivingEntity owner, Entity other, Player observer, EntityDamageEvent incoming) {
            run(hat,owner,other,observer,incoming,null);
        }

        public void run(Hat hat, LivingEntity owner, Entity other, Player observer, EntityDamageEvent incoming,
                        List<org.bukkit.inventory.ItemStack> drops) {
            run(hat,owner,other,observer,incoming,drops,null,null,new RuleVariables());
        }

        public void walk(Player player, org.bukkit.Location from, org.bukkit.Location to) {
            walk(player,from,to,null);
        }

        public void walk(Player player, org.bukkit.Location from, org.bukkit.Location to, RuleWait.Delay delay) {
            runBlocks(Hat.ARMOUR_WALK,hats.get(Hat.ARMOUR_WALK),player,null,player,null,null,from,to,new RuleVariables(),delay);
        }

        public void runMob(Hat hat,LivingEntity owner,Entity other,Player observer,EntityDamageEvent incoming,
                           List<org.bukkit.inventory.ItemStack> drops,RuleVariables state) {
            run(hat,owner,other,observer,incoming,drops,null,null,state);
        }

        private void run(Hat hat, LivingEntity owner, Entity other, Player observer, EntityDamageEvent incoming,
                         List<org.bukkit.inventory.ItemStack> drops, org.bukkit.Location from, org.bukkit.Location to,
                         RuleVariables variables) {
            runBlocks(hat,hats.get(hat),owner,other,observer,incoming,drops,from,to,variables,null);
        }

        private void runBlocks(Hat hat, List<RuleBlock> blocks, LivingEntity owner, Entity other, Player observer,
                               EntityDamageEvent incoming, List<org.bukkit.inventory.ItemStack> drops,
                               org.bukkit.Location from, org.bukkit.Location to, RuleVariables variables, RuleWait.Delay delay) {
            if (blocks == null || blocks.isEmpty() || running() || owner == null) return;
            RUNNING.set(true);
            try {
                // Only the walk/wear hats offer Wait; neither has a live damage or loot event.
                RuleWait.Delay guarded = delay == null ? null : (ticks,resume) -> delay.schedule(ticks,() -> {
                    RUNNING.set(true);
                    try { resume.run(); }
                    finally {
                        variables.detachEventLists();
                        RUNNING.remove();
                    }
                });
                ConsumableScriptInterpreter<LivingEntity> interpreter = new ConsumableScriptInterpreter<>(
                    new Host(observer, hat == Hat.ARMOUR_WORN, from),guarded);
                ConsumableScriptInterpreter.Damage context = incoming == null ? null : new ConsumableScriptInterpreter.Damage(
                    other == null ? "" : other instanceof Player ? "player" : "mob",
                    other == null ? null : other.getName(), damageHearts(hat, incoming),
                    () -> { if (canCancel(hat)) incoming.setCancelled(true); },
                    amount -> {
                        if (other instanceof LivingEntity target && target.isValid() && !target.isDead() && Double.isFinite(amount))
                            target.damage(Math.clamp(amount, 0, 10) * 2,
                                DamageSource.builder(DamageType.GENERIC).build());
                    }, incoming.getCause().name().toLowerCase(Locale.ROOT));
                LivingEntity target = (hat == Hat.SWORD_HIT || hat == Hat.SWORD_DAMAGED || hat == Hat.MOB_ATTACK) && other instanceof LivingEntity hit ? hit : owner;
                var inputs = new LinkedHashMap<String,Object>();
                var otherLocation = other == null ? null : other.getLocation();
                var mobLocation = hat.name().startsWith("MOB_") ? owner.getLocation() : null;
                if (otherLocation != null) { inputs.put("damager-location",otherLocation); inputs.put("damager",other); inputs.put("target",other); }
                if (mobLocation != null) {
                    inputs.put("mob-location",mobLocation);
                    inputs.put("location",mobLocation);
                    inputs.put("mob",owner);
                    inputs.put("mob-name",owner.getName());
                    inputs.put("mob-type",owner.getType().getKey().asString());
                }
                Map<String,List<ConsumableScriptInterpreter.Entry<LivingEntity>>> lists = drops == null ? Map.of()
                    : Map.of("items",ConsumableScriptProfile.stackDrops(drops));
                interpreter.runEvent(blocks, owner, target, new ConsumableScriptInterpreter.EventValues<>(
                    lists, RulePositions.Point.of(from), RulePositions.Point.of(to), context, variables, Map.copyOf(inputs)),variables);
            } finally {
                variables.detachEventLists();
                RUNNING.remove();
            }
        }
    }

    static double appliedDamageHearts(double finalDamage, double remainingHealth) {
        return Math.max(0, Math.min(finalDamage, remainingHealth)) / 2.0;
    }

    private static double damageHearts(Hat hat, EntityDamageEvent event) {
        if ((hat == Hat.SWORD_DAMAGED || hat == Hat.SHIELD_HIT) && event.getEntity() instanceof LivingEntity target)
            return appliedDamageHearts(event.getFinalDamage(), target.getHealth());
        if (hat == Hat.SHIELD_BLOCK) return shieldBlockedDamage(event) / 2.0;
        return Math.max(0, event.getFinalDamage()) / 2.0;
    }

    @SuppressWarnings("deprecation")
    public static double shieldBlockedDamage(EntityDamageEvent event) {
        var modifier=EntityDamageEvent.DamageModifier.BLOCKING;
        return event.isApplicable(modifier) ? Math.max(0,-event.getDamage(modifier)) : 0;
    }

    private static final class Host implements ConsumableScriptInterpreter.Host<LivingEntity> {
        private final Player observer;
        private final boolean equipped;
        private final org.bukkit.Location previous;
        private boolean planted;
        Host(Player observer, boolean equipped, org.bukkit.Location previous) {
            this.observer = observer;
            this.equipped = equipped;
            this.previous = previous;
        }
        @Override public void plant(LivingEntity owner, String flower, RulePositions.Point point) {
            if (planted || previous == null || !(owner instanceof Player player)) return;
            var world = previous.getWorld();
            if (!point.belongsTo(world) || Math.floor(point.x()) != previous.getBlockX()
                || Math.floor(point.y()) != previous.getBlockY() || Math.floor(point.z()) != previous.getBlockZ()
                || previous.getBlockY() <= world.getMinHeight()
                || !world.isChunkLoaded(previous.getBlockX() >> 4, previous.getBlockZ() >> 4)) return;
            var place = previous.getBlock();
            var ground = place.getRelative(org.bukkit.block.BlockFace.DOWN);
            var material = Material.matchMaterial(flower);
            if (material == null || ground.getType() != Material.GRASS_BLOCK || !place.getType().isAir()
                || !place.canPlace(material.createBlockData())) return;
            planted = true;
            var check = new org.bukkit.event.block.BlockPlaceEvent(place,place.getState(),ground,
                new org.bukkit.inventory.ItemStack(material),player,true,EquipmentSlot.HAND);
            org.bukkit.Bukkit.getPluginManager().callEvent(check);
            if (!check.isCancelled() && check.canBuild() && place.getType().isAir()
                && ground.getType() == Material.GRASS_BLOCK) place.setType(material,true);
        }
        @Override public void timer(LivingEntity entity, int seconds, int every, List<RuleBlock> children) {}
        @Override public void mining(LivingEntity entity, int seconds, List<RuleBlock> children) {}
        @Override public Iterable<LivingEntity> nearby(LivingEntity owner, int radius) {
            var location = owner.getLocation();
            return location.getNearbyPlayers(radius).stream().filter(p -> !p.equals(owner) &&
                p.getLocation().distanceSquared(location) <= radius * radius).limit(24).map(LivingEntity.class::cast).toList();
        }
        @Override public double health(LivingEntity entity) { return entity == null ? Double.NaN : entity.getHealth() / 2; }
        @Override public double maxHealth(LivingEntity entity) {
            var attribute = entity == null ? null : entity.getAttribute(Attribute.MAX_HEALTH);
            return attribute == null ? Double.NaN : attribute.getValue() / 2;
        }
        @Override public boolean hurt(LivingEntity entity) { return health(entity) < maxHealth(entity); }
        @Override public void heal(LivingEntity entity, int hearts) { healExact(entity, hearts); }
        @Override public void healExact(LivingEntity entity, double hearts) {
            if (Double.isFinite(hearts) && hearts > 0 && entity != null && !entity.isDead() && hurt(entity))
                entity.setHealth(Math.min(maxHealth(entity) * 2, entity.getHealth() + hearts * 2));
        }
        @Override public void giveEffect(LivingEntity entity, String effect, int level, int seconds) {
            if (entity == null || entity.isDead()) return;
            var type = RuleEffectNames.sharedType(effect);
            // Periodic equipment refreshes leases only. Do not replace a longer or stronger external effect.
            if (type == null || equipped && type.isInstant()) return;
            int ticks = equipped ? Math.min(25, seconds * 20) : seconds * 20;
            PotionEffect current = entity.getPotionEffect(type);
            if (!equipped || current == null ||
                current.getAmplifier() <= level - 1 && !current.isInfinite() && current.getDuration() < ticks)
                entity.addPotionEffect(new PotionEffect(type, ticks, level - 1));
        }
        @Override public void message(LivingEntity entity, String message) {
            Player player = entity instanceof Player p ? p : observer;
            if (player != null && player.isOnline()) player.sendMessage(Component.text(message));
        }
        @Override public Iterable<LivingEntity> onlinePlayers() { return List.copyOf(org.bukkit.Bukkit.getOnlinePlayers()); }
        @Override public boolean canMessagePlayer(LivingEntity entity) { return entity instanceof Player p && p.isOnline(); }
        @Override public void warning(String message) { org.bukkit.Bukkit.getLogger().warning(message); }
        @Override public String playerName(LivingEntity entity) { return entity == null ? "" : entity.getName(); }
        @Override public int itemCount(LivingEntity entity, String material) {
            if (!(entity instanceof Player player)) return 0;
            Material type = Material.matchMaterial(material);
            if (type == null) return 0;
            int count = 0;
            for (var item : player.getInventory().getContents()) if (item != null && item.getType() == type) count += item.getAmount();
            return count;
        }
        @Override public String heldItem(LivingEntity entity, String hand) {
            if (entity == null || entity.getEquipment() == null) return "minecraft:air";
            var stack = entity.getEquipment().getItem("off".equals(hand) ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND);
            return stack.getType().getKey().toString();
        }
        @Override public double worldTime(LivingEntity entity) { return entity == null ? Double.NaN : entity.getWorld().getTime(); }
        @Override public String worldText(LivingEntity entity, String property) {
            if (entity == null) return "";
            var world = entity.getWorld();
            return switch (property) {
                case "name" -> world.getName();
                case "dimension" -> world.getKey().toString();
                case "biome" -> entity.getLocation().getBlock().getBiome().getKey().toString();
                case "weather" -> world.isThundering() ? "thunder" : world.hasStorm() ? "rain" : "clear";
                default -> "";
            };
        }
        @Override public RulePositions.Point position(LivingEntity entity) {
            if (entity == null) return null;
            var pos = entity.getLocation();
            return RulePositions.Point.of(pos);
        }
    }

    public static Program compile(Object raw, Profile profile) {
        if (raw == null || raw instanceof List<?> empty && empty.isEmpty()) return new Program(Map.of(),List.of(),List.of());
        if (!(raw instanceof List<?> roots) || roots.size() != 1 || !(roots.getFirst() instanceof Map<?, ?> root)
            || !ROOT.equals(root.get("type")) || !(root.get("children") instanceof List<?> hats))
            throw new IllegalArgumentException("Open this script in ScriptBlocks before saving.");
        Map<Hat, List<RuleBlock>> result = new LinkedHashMap<>();
        List<TimedHat> timers = new ArrayList<>(), mobTimers = new ArrayList<>();
        int[] count = {1};
        for (Object row : hats) {
            if (++count[0] > 24 || !(row instanceof Map<?, ?> node))
                throw new IllegalArgumentException("Use at most 24 blocks.");
            Hat hat = profile.hats.stream().filter(h -> h.id.equals(node.get("type"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("That event does not run for this item or mob."));
            Object children = node.containsKey("children") ? node.get("children") : List.of();
            var validated = canWait(hat)
                ? ConsumableScriptBlocks.checkWaitingArmourBody(children,hat == Hat.ARMOUR_WALK,count)
                : ConsumableScriptBlocks.checkAttachmentBody(children,hat.damage,false,count);
            validateBody(validated, hat);
            var available = new LinkedHashMap<>(eventValues(hat));
            if (available.containsKey("items")) available.put("items","item");
            ConsumableScriptBlocks.checkAttachmentValues(validated,available);
            result.computeIfAbsent(hat, ignored -> new ArrayList<>()).addAll(validated);
            if (hat == Hat.ARMOUR_WORN || hat == Hat.MOB_TICK) {
                int period = armourInterval(node);
                if (!validated.isEmpty()) (hat == Hat.ARMOUR_WORN ? timers : mobTimers)
                    .add(new TimedHat(period,List.copyOf(validated)));
            }
        }
        result.replaceAll((hat, blocks) -> List.copyOf(blocks));
        return new Program(result,timers,mobTimers);
    }

    static int armourInterval(Map<?,?> node) {
        Object amount = node.containsKey("interval") ? node.get("interval") : 1;
        Object unit = node.containsKey("unit") ? node.get("unit") : "seconds";
        return RuleInterval.ticks(amount,unit);
    }

    private static boolean canCancel(Hat hat) {
        return hat == Hat.ARMOUR_HURT || hat == Hat.ARMOUR_FIRE || hat == Hat.MOB_HURT;
    }

    private static boolean canWait(Hat hat) {
        return hat == Hat.ARMOUR_WALK || hat == Hat.ARMOUR_WORN;
    }

    private static void validateBody(List<RuleBlock> blocks, Hat hat) {
        for (RuleBlock block : blocks) {
            if (!(RuleWait.ACTION.equals(block.type()) && canWait(hat) || BODY.contains(block.type()) || RuleMobActions.ACTIONS.contains(block.type()) || RuleSignals.ACTIONS.contains(block.type()) || RuleInventory.DROP.equals(block.type()) || RuleWorldActions.ACTIONS.contains(block.type()) || RuleMobSpawns.isSpawn(block.type())) || "cancel-hit".equals(block.type()) &&
                !canCancel(hat) || "plant-flower".equals(block.type()) && hat != Hat.ARMOUR_WALK)
                throw new IllegalArgumentException("That action does not run under “" + hat.label + "”.");
            validateBody(block.children(), hat);
            validateBody(block.otherwise(), hat);
        }
    }

    private static Map<String, String> eventValues(Hat hat) {
        Map<String,String> fields = switch (hat) {
                case ARMOUR_WALK -> Map.of("from","previous location","to","new location");
                case SWORD_DAMAGED -> Map.of("applied-damage", "Damage dealt", "damager", hat.entityLabel);
                case SHIELD_HIT -> Map.of("damage","Damage taken","damager",hat.entityLabel);
                case SHIELD_BLOCK -> Map.of("damage","Damage blocked","damager",hat.entityLabel);
                case ARMOUR_HURT, MOB_HURT -> Map.of("damage", "Damage", "damager", hat.entityLabel, "cause", "Damage cause");
                default -> hat.damage ? Map.of("damage", "Damage", "damager", hat.entityLabel) : Map.of();
            };
        var playerFields = new LinkedHashMap<>(fields);
        if (hat.name().startsWith("MOB_")) {
            playerFields.put("mob","Mob");
            playerFields.put("location",hat == Hat.MOB_DEATH ? "Death location" : "Location");
            if (hat == Hat.MOB_ATTACK) playerFields.put("target","Target");
            if (hat == Hat.MOB_SHOT) playerFields.put("target","Projectile");
            if (hat == Hat.MOB_DEATH) playerFields.put("items","Drops");
        }
        else playerFields.put("player","player");
        return Map.copyOf(playerFields);
    }

    public static WebViewField editor(String field, Object raw, Profile profile) {
        var source = ConsumableScriptBlocks.editor(null).attributes();
        Gson gson = new Gson();
        List<Map<String, Object>> standard = gson.fromJson(source.get("$catalogue"),
            new TypeToken<List<Map<String, Object>>>() {}.getType());
        List<Map<String, Object>> catalogue = new ArrayList<>();
        for (Hat hat : profile.hats) {
            List<String> heading = switch (hat) {
                case SWORD_HIT -> List.of("When", "{player}", "hits", "{damager}", "with this sword");
                case SWORD_DAMAGED -> List.of("When", "{player}", "hurts", "{damager}", "with this sword");
                case SHIELD_HIT -> List.of("When", "{player}", "is hit while holding this shield");
                case SHIELD_BLOCK -> List.of("When", "{player}", "blocks a hit with this shield");
                case ARMOUR_WALK -> List.of("When", "{player}", "walks in this armour");
                case ARMOUR_WORN -> List.of("Every", "[[interval]]", "[[unit]]", "while", "{player}", "wears this armour");
                case MOB_TICK -> List.of("Every", "[[interval]]", "[[unit]]", "while this mob is loaded");
                case ARMOUR_HURT -> List.of("When", "{player}", "is hurt in this armour");
                case ARMOUR_FIRE -> List.of("When", "{player}", "is burned in this armour");
                default -> List.of();
            };
            List<Map<String,Object>> fields = hat == Hat.ARMOUR_WORN || hat == Hat.MOB_TICK
                ? RuleInterval.fields("interval",1,"seconds") : List.of();
            catalogue.add(ConsumableScriptBlocks.eventHeading(Map.of("id", hat.id, "label", hat.label, "category", "event",
                "contexts", List.of(ATTACH), "children", hat == Hat.ARMOUR_WALK ? "WALK" : hat.damage ? "DAMAGE" : "TIMER", "event-values", eventValues(hat),
                "fields", fields), heading));
        }
        for (Map<String, Object> block : standard)
            if ((!"plant-flower".equals(block.get("id")) || profile == Profile.ARMOUR) && (BODY.contains(block.get("id")) || RuleMobActions.ACTIONS.contains(block.get("id")) || RuleSignals.ACTIONS.contains(block.get("id")) || (profile == Profile.MOB && RuleInventory.DROP.equals(block.get("id"))) || RuleWorldActions.ACTIONS.contains(block.get("id")) || RuleMobSpawns.isSpawn(block.get("id"))) && (!"cancel-hit".equals(block.get("id")) || profile == Profile.ARMOUR || profile == Profile.MOB))
                catalogue.add(block);
        if (profile == Profile.ARMOUR) catalogue.add(Map.of(
            "id",RuleWait.ACTION,"label","wait","category","control","contexts",List.of("WALK","TIMER"),
            "context-warning","Use Wait under a walk or wear event. Damage events must finish immediately.",
            "fields", List.of(Map.of("id","amount","kind","number-value","initial",1),
                Map.of("id","unit","kind","choice","initial","seconds","choices",List.of("seconds","ticks")))));
        var options = new LinkedHashMap<String, Object>();
        options.put("root-type", ROOT);
        options.put("root-context", ATTACH);
        options.put("root-default", Map.of("type", ROOT));
        String target = switch (profile) { case MOB -> "mob"; case ARMOUR -> "armour"; case SWORD -> "sword"; case SHIELD -> "shield"; };
        options.put("workspace-context", Map.of("targetKind", target, "extensionsEnabled", false));
        options.put("reporters", source.get("$reporters"));
        options.put("max-blocks", 24);
        options.put("max-depth", 6);
        return RuleWorkspace.field(field, raw == null ? List.of() : raw, catalogue, options);
    }

    private static List<?> rows(Object raw) { return raw instanceof List<?> list ? list : raw == null ? List.of() : List.of(raw); }

    private static boolean owned(Object value) {
        return value instanceof Map<?, ?> row && Boolean.TRUE.equals(row.get("gear-script"));
    }

    public static Object gearBlocks(Object original, Profile profile) {
        if (original instanceof Map<?, ?> map)
            for (Object entry : rows(map.get(profile.trigger)))
                if (owned(entry) && entry instanceof Map<?, ?> row)
                    for (Object action : rows(row.get("actions")))
                        if (action instanceof Map<?, ?> mapAction && ACTION.equals(mapAction.get("type")))
                            return mapAction.get("blocks");
        return List.of();
    }

    public static void saveGear(Map<String, Object> item, Object original, Profile profile, Object raw) {
        var notes = ScriptWorkspaceNotes.fromWorkspace(raw);
        var layout = ScriptWorkspaceLayout.fromWorkspace(raw);
        compile(raw, profile);
        Map<String, Object> abilities = new LinkedHashMap<>();
        if (original instanceof Map<?, ?> map) map.forEach((key, value) -> abilities.put(String.valueOf(key), value));
        var saved = new ArrayList<Object>(rows(abilities.get(profile.trigger)));
        saved.removeIf(AttachedScripts::owned);
        if (raw instanceof List<?> roots && !roots.isEmpty() && roots.getFirst() instanceof Map<?, ?> root
            && root.get("children") instanceof List<?> hats && (!hats.isEmpty() || !notes.isEmpty() || !layout.isEmpty()))
            saved.add(Map.of("gear-script", true, "slot", profile == Profile.ARMOUR ? "armor" : "hand",
                "actions", List.of(Map.of("type", ACTION, "blocks", raw))));
        if (saved.isEmpty()) abilities.remove(profile.trigger); else abilities.put(profile.trigger, saved);
        if (abilities.isEmpty()) item.remove("abilities"); else item.put("abilities", abilities);
    }
}
