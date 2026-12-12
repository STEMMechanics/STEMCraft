package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Explicit entity inputs. Entity references are kept only for the current script run. */
public final class RuleMobActions {
    public static final Set<String> ACTIONS = Set.of("teleport-entity", "equip-mob", "clear-mob-slot", "mount-entity", "dismount-entity");
    public static final List<String> SLOTS = List.of("hand", "off_hand", "head", "chest", "legs", "feet");
    public static final Set<String> REFERENCES = Set.of("owner", "player", "mob", "damager", "target", "spawned-mob", "entry-mob");

    private RuleMobActions() {}

    public static String reference(Object raw) {
        if (raw instanceof String id) {
            if (REFERENCES.contains(id)) return id;
            if (id.startsWith("spawn:")) return "spawn:"+spawnId(id.substring(6));
            if (id.startsWith("variable:")) return "variable:"+RuleVariables.name(id.substring(9));
        }
        throw new IllegalArgumentException("Connect a player or mob chip.");
    }

    public static String spawnId(Object raw) {
        if (raw instanceof String id && id.matches("[a-z0-9-]{1,48}")) return id;
        throw new IllegalArgumentException("Invalid spawn chip ID.");
    }

    static String slot(Object raw) {
        if (raw instanceof String id && SLOTS.contains(id)) return id;
        throw new IllegalArgumentException("Choose an equipment slot.");
    }

    static String equipment(Object raw) {
        if (raw instanceof String id && (TypedProcedures.isAlias(id) || Set.of("tool","held-main","held-off","held-main-owner","held-off-owner").contains(id)
            || id.startsWith("new:") && material(id.substring(4)) != null)) return id;
        throw new IllegalArgumentException("Connect an item stack or enter a Minecraft item ID.");
    }

    public static Map<String,Object> validate(String action, Map<?,?> args, boolean item) {
        if (!ACTIONS.contains(action)) throw new IllegalArgumentException("Unknown mob action.");
        String who = reference(args.get("subject"));
        return switch (action) {
            case "teleport-entity" -> Map.of("subject",who,"position",item
                ? RulePositions.normalizeItemLocation(args.get("position")) : RulePositions.normalize(args.get("position")));
            case "equip-mob" -> Map.of("subject",who,"slot",slot(args.get("slot")),"equipment",equipment(args.get("equipment")));
            case "clear-mob-slot" -> Map.of("subject",who,"slot",slot(args.get("slot")));
            default -> Map.of("subject",who,"mount",reference(args.get("mount")));
        };
    }

    public static List<Map<String,Object>> catalogue(List<String> contexts) {
        return List.of(spec("teleport-entity","teleport",contexts,field("subject","","mob-reference"),field("position","to","position")),
            spec("equip-mob","equip",contexts,field("subject","","mob-reference"),field("equipment","with","mob-equipment"),slotField()),
            spec("clear-mob-slot","clear equipment on",contexts,field("subject","","mob-reference"),slotField()),
            spec("mount-entity","put rider",contexts,field("subject","","mob-reference"),field("mount","on","mob-reference")),
            spec("dismount-entity","remove rider",contexts,field("subject","","mob-reference"),field("mount","from","mob-reference")));
    }

    @SafeVarargs
    private static Map<String,Object> spec(String id,String label,List<String> contexts,Map<String,Object>... fields) {
        return Map.of("id",id,"label",label,"category","mobs","contexts",contexts,"fields",List.of(fields),"children","");
    }

    private static Map<String,Object> field(String id,String label,String kind) {
        return Map.of("id",id,"label",label,"kind",kind);
    }

    private static Map<String,Object> slotField() {
        return Map.of("id","slot","label","slot","kind","choice","choices",SLOTS,"initial","head");
    }

    private static Material material(String id) {
        Material material = Material.matchMaterial(id);
        return material != null && material.isItem() && !material.isAir() ? material : null;
    }

    public static boolean exists(Entity entity) {
        return entity != null && entity.isValid() && !entity.isDead();
    }

    public static Location loadedLocation(Entity actor, RulePositions.Point point) {
        if (point == null || !Double.isFinite(point.x()) || !Double.isFinite(point.y()) || !Double.isFinite(point.z())) return null;
        World world = point.world() != null ? Bukkit.getWorld(point.world()) : actor == null ? null : actor.getWorld();
        if (world == null || point.y() < world.getMinHeight() || point.y() >= world.getMaxHeight()
            || Math.abs(point.x()) >= 30_000_000 || Math.abs(point.z()) >= 30_000_000) return null;
        var at = new Location(world,point.x(),point.y(),point.z());
        return world.isChunkLoaded(at.getBlockX() >> 4,at.getBlockZ() >> 4) ? at : null;
    }

    public static List<LivingEntity> nearby(Entity actor, RulePositions.Point point, int radius) {
        Location at = loadedLocation(actor,point);
        if (at == null) return List.of();
        return at.getWorld().getNearbyEntities(at,radius,radius,radius,e -> e instanceof org.bukkit.entity.Mob
            && exists(e) && e.getLocation().distanceSquared(at) <= radius * radius).stream()
            .map(LivingEntity.class::cast).sorted(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(at)))
            .limit(24).toList();
    }

    public static void run(String action, Map<String,Object> args, Function<String,Entity> entities,
                           RulePositions.Point point, Function<String,ItemStack> stacks) {
        Entity subject = entities.apply((String)args.get("subject"));
        if (!exists(subject)) throw new IllegalArgumentException("That entity is no longer available. Check that it exists first.");
        switch (action) {
            case "teleport-entity" -> {
                Location destination = loadedLocation(subject,point);
                if (destination == null || !destination.getBlock().isPassable())
                    throw new IllegalArgumentException("Teleport needs a clear location in a loaded chunk.");
                if (!subject.teleport(destination)) throw new IllegalArgumentException("The server did not allow that teleport.");
            }
            case "equip-mob", "clear-mob-slot" -> {
                if (!(subject instanceof org.bukkit.entity.Mob mob) || mob.getEquipment() == null)
                    throw new IllegalArgumentException("This block needs a mob that can wear equipment.");
                EquipmentSlot slot = EquipmentSlot.valueOf(((String)args.get("slot")).toUpperCase(Locale.ROOT));
                ItemStack stack = null;
                if ("equip-mob".equals(action)) {
                    String input = (String)args.get("equipment");
                    stack = input.startsWith("new:") ? new ItemStack(material(input.substring(4))) : stacks.apply(input);
                    if (stack == null || stack.getType().isAir()) throw new IllegalArgumentException("Connect a non-empty item stack.");
                    stack = stack.clone();
                    stack.setAmount(1);
                }
                mob.getEquipment().setItem(slot,stack);
                // Script equipment is not a way to mint loot.
                mob.getEquipment().setDropChance(slot,0);
            }
            case "mount-entity", "dismount-entity" -> {
                Entity mount = entities.apply((String)args.get("mount"));
                if (!exists(mount) || mount.equals(subject) || mount instanceof Player || !mount.getWorld().equals(subject.getWorld()))
                    throw new IllegalArgumentException("Connect a different, loaded mob in the same world as the rider.");
                if ("dismount-entity".equals(action)) mount.removePassenger(subject);
                else if (!mount.addPassenger(subject)) throw new IllegalArgumentException("That rider could not mount the mob.");
            }
            default -> throw new IllegalArgumentException("Unknown mob action.");
        }
    }
}
