package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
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
    public static final Set<String> ACTIONS = Set.of("teleport-entity", "equip-mob", "clear-mob-slot", "mount-entity", "dismount-entity",
        "navigate-mob","glow-mob","stop-glowing-mob","baby-mob","adult-mob","colour-sheep","size-slime","remove-script-mob",
        "burn-in-sunlight","no-sunlight-burning","calm-mob","wake-mob","tag-mob","scale-mob");
    public static final List<String> SLOTS = List.of("hand", "off_hand", "head", "chest", "legs", "feet");
    public static final Set<String> REFERENCES = Set.of("owner", "player", "mob", "damager", "target", "spawned-mob", "entry-mob");

    private static final org.bukkit.NamespacedKey TAG = java.util.Objects.requireNonNull(
        org.bukkit.NamespacedKey.fromString("stemcraft:scriptblocks_mob_tag"));

    private RuleMobActions() {}

    public static String tagOf(Entity mob) {
        return mob == null ? "" : mob.getPersistentDataContainer().getOrDefault(TAG,org.bukkit.persistence.PersistentDataType.STRING,"");
    }

    static void inheritGroup(Entity parent, Entity child) {
        String tag = tagOf(parent);
        if (!tag.isEmpty()) child.getPersistentDataContainer().set(TAG,org.bukkit.persistence.PersistentDataType.STRING,tag);
    }

    private static String groupTag(Object raw) {
        if (raw instanceof String text && text.matches("[a-z0-9][a-z0-9_-]{0,31}")) return text;
        throw new IllegalArgumentException("Use a mob tag of 1 to 32 lowercase letters, digits, dashes or underscores.");
    }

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
            case "teleport-entity", "navigate-mob" -> Map.of("subject",who,"position",item
                ? RulePositions.normalizeItemLocation(args.get("position")) : RulePositions.normalize(args.get("position")));
            case "equip-mob" -> Map.of("subject",who,"slot",slot(args.get("slot")),"equipment",equipment(args.get("equipment")));
            case "clear-mob-slot" -> Map.of("subject",who,"slot",slot(args.get("slot")));
            case "mount-entity", "dismount-entity" -> Map.of("subject",who,"mount",reference(args.get("mount")));
            case "colour-sheep" -> {
                Object raw = args.get("colour");
                if (raw instanceof String literal) {
                    DyeColor colour = woolColour(literal);
                    if (colour == null) throw new IllegalArgumentException("Use a Minecraft wool colour such as white or light blue.");
                    yield Map.of("subject",who,"colour",colour.name().toLowerCase(Locale.ROOT));
                }
                yield Map.of("subject",who,"colour",item ? RuleExpressions.basicTextOperand(raw) : RuleExpressions.textOperand(raw));
            }
            case "tag-mob" -> Map.of("subject",who,"tag",groupTag(args.get("tag")));
            case "scale-mob" -> {
                Object raw = args.get("scale");
                if (raw instanceof Number n && !validScale(n.doubleValue()))
                    throw new IllegalArgumentException("Choose a mob scale from 0.5 to 2.");
                Object size = item ? RuleExpressions.basicNumber(raw) : RuleExpressions.numberOperand(raw,(op,reporter,input) -> {
                    if (Set.of("damage","applied-damage","entry-count","player-health","player-max-health","world-time").contains(reporter))
                        return reporter;
                    throw new IllegalArgumentException("Connect a number or a maths block for mob size.");
                });
                yield Map.of("subject",who,"scale",size);
            }
            case "size-slime" -> {
                if (!(args.get("size") instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < 1 || n.intValue() > 4)
                    throw new IllegalArgumentException("Choose a slime size from 1 to 4.");
                yield Map.of("subject",who,"size",n.intValue());
            }
            default -> Map.of("subject",who);
        };
    }

    public static List<Map<String,Object>> catalogue(List<String> contexts) {
        return List.of(spec("teleport-entity","teleport",contexts,field("subject","","mob-reference"),field("position","to","position")),
            spec("equip-mob","equip",contexts,field("subject","","mob-reference"),field("equipment","with","mob-equipment"),slotField()),
            spec("clear-mob-slot","clear equipment on",contexts,field("subject","","mob-reference"),slotField()),
            spec("mount-entity","put rider",contexts,field("subject","","mob-reference"),field("mount","on","mob-reference")),
            spec("dismount-entity","remove rider",contexts,field("subject","","mob-reference"),field("mount","from","mob-reference")),
            spec("navigate-mob","move",contexts,field("subject","","mob-reference"),field("position","toward","position")),
            spec("glow-mob","make glow",contexts,field("subject","","mob-reference")),
            spec("stop-glowing-mob","stop glowing",contexts,field("subject","","mob-reference")),
            spec("baby-mob","make baby",contexts,field("subject","","mob-reference")),
            spec("adult-mob","make adult",contexts,field("subject","","mob-reference")),
            spec("colour-sheep","set wool colour of",contexts,field("subject","","mob-reference"),
                Map.of("id","colour","label","to","kind","mob-text","initial","white")),
            spec("size-slime","set slime size",contexts,field("subject","","mob-reference"),
                Map.of("id","size","label","to","kind","number","initial",2,"min",1,"max",4)),
            spec("remove-script-mob","remove my spawned mob",contexts,field("subject","","mob-reference")),
            spec("burn-in-sunlight","make zombie burn in sunlight",contexts,field("subject","","mob-reference")),
            spec("no-sunlight-burning","stop zombie burning in sunlight",contexts,field("subject","","mob-reference")),
            spec("calm-mob","calm",contexts,field("subject","","mob-reference")),
            spec("wake-mob","wake up",contexts,field("subject","","mob-reference")),
            spec("scale-mob","set size of",contexts,field("subject","","mob-reference"),
                Map.of("id","scale","label","to","kind","number-value","initial",2)),
            spec("tag-mob","tag",contexts,field("subject","","mob-reference"),
                Map.of("id","tag","label","as","kind","text","initial","lantern-group")));
    }

    @SafeVarargs
    private static Map<String,Object> spec(String id,String label,List<String> contexts,Map<String,Object>... fields) {
        var fieldList = new java.util.ArrayList<Map<String,Object>>(fields.length);
        for (var field : fields) fieldList.add(field);
        return Map.of("id",id,"label",label,"category","mobs","contexts",contexts,"fields",List.copyOf(fieldList),"children","");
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

    /** Accept common spelling and separator styles while only allowing Minecraft wool colours. */
    private static DyeColor woolColour(String text) {
        if (text == null || text.length() > 40) return null;
        String id = text.strip().toUpperCase(Locale.ROOT).replaceAll("[ -]+","_").replace("GREY","GRAY");
        try {
            return DyeColor.valueOf(id);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static void heal(org.bukkit.entity.LivingEntity entity,double hearts) {
        if (!exists(entity) || !Double.isFinite(hearts) || hearts <= 0) return;
        var maximum = entity.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        if (maximum == null) return;
        double health = entity.getHealth(), max = maximum.getValue();
        if (health < max) entity.setHealth(Math.min(max, health + hearts * 2));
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
        if (radius < 1 || radius > 32) return List.of();
        Location at = loadedLocation(actor,point);
        if (at == null) return List.of();
        return at.getWorld().getNearbyEntities(at,radius,radius,radius,e -> e instanceof org.bukkit.entity.Mob
            && exists(e) && e.getLocation().distanceSquared(at) <= radius * radius).stream()
            .map(LivingEntity.class::cast).sorted(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(at)))
            .limit(24).toList();
    }

    public static void run(String action, Map<String,Object> args, Function<String,Entity> entities,
                           RulePositions.Point point, Function<String,ItemStack> stacks) {
        run(action,args,entities,point,stacks,null);
    }

    public static void run(String action,Map<String,Object> args,Function<String,Entity> entities,
                           RulePositions.Point point,Function<String,ItemStack> stacks,Entity actor) {
        run(action,args,entities,point,stacks,actor,input -> input instanceof String text ? text : null);
    }

    public static void run(String action,Map<String,Object> args,Function<String,Entity> entities,
                           RulePositions.Point point,Function<String,ItemStack> stacks,Entity actor,
                           Function<Object,String> text) {
        run(action,args,entities,point,stacks,actor,text,input -> input instanceof Number n ? n.doubleValue() : Double.NaN);
    }

    public static void run(String action,Map<String,Object> args,Function<String,Entity> entities,
                           RulePositions.Point point,Function<String,ItemStack> stacks,Entity actor,
                           Function<Object,String> text,java.util.function.ToDoubleFunction<Object> number) {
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
            default -> changeOwnedMob(action,args,subject,point,actor,text,number);
        }
    }

    private static void changeOwnedMob(String action,Map<String,Object> args,Entity subject,RulePositions.Point point,Entity actor,
                                       Function<Object,String> text,java.util.function.ToDoubleFunction<Object> number) {
        if (!(subject instanceof org.bukkit.entity.Mob mob) || !RuleMobSpawns.owns(mob,actor)) return;
        if (actor != null && (!actor.getWorld().equals(mob.getWorld()) || actor.getLocation().distanceSquared(mob.getLocation()) > 256))
            return;
        switch (action) {
            case "navigate-mob" -> {
                var to = loadedLocation(mob,point);
                if (to != null && to.getWorld().equals(mob.getWorld()) && to.distanceSquared(mob.getLocation()) <= 144
                    && to.getBlock().isPassable()) mob.getPathfinder().moveTo(to,.8);
            }
            case "glow-mob", "stop-glowing-mob" -> mob.setGlowing("glow-mob".equals(action));
            case "baby-mob", "adult-mob" -> {
                if (mob instanceof org.bukkit.entity.Ageable ageable) {
                    if ("baby-mob".equals(action)) ageable.setBaby();
                    else ageable.setAdult();
                }
            }
            case "colour-sheep" -> {
                if (mob instanceof org.bukkit.entity.Sheep sheep) {
                    DyeColor colour = woolColour(text.apply(args.get("colour")));
                    if (colour != null) sheep.setColor(colour);
                }
            }
            case "size-slime" -> {
                if (mob instanceof org.bukkit.entity.Slime slime) slime.setSize(((Number)args.get("size")).intValue());
            }
            case "burn-in-sunlight", "no-sunlight-burning" -> {
                if (mob instanceof org.bukkit.entity.Zombie zombie) {
                    boolean burn = "burn-in-sunlight".equals(action);
                    zombie.setShouldBurnInDay(burn);
                    if (!burn && zombie.getFireTicks() > 0) zombie.setFireTicks(0);
                }
            }
            case "calm-mob", "wake-mob" -> {
                if ("calm-mob".equals(action) && mob.getTarget() != null) mob.setTarget(null);
                mob.setAware("wake-mob".equals(action));
            }
            case "scale-mob" -> {
                double requested = number.applyAsDouble(args.get("scale"));
                if (validScale(requested)) scale(mob,requested);
            }
            case "tag-mob" -> mob.getPersistentDataContainer().set(TAG,org.bukkit.persistence.PersistentDataType.STRING,(String)args.get("tag"));
            case "remove-script-mob" -> {
                if (mob.getPassengers().isEmpty() && !mob.isInsideVehicle()) mob.remove();
            }
            default -> throw new IllegalArgumentException("Unknown mob action.");
        }
    }


    static boolean validScale(double size) {
        return Double.isFinite(size) && size >= .5 && size <= 2;
    }

    private static void scale(org.bukkit.entity.Mob mob,double scale) {
        var attribute = mob.getAttribute(org.bukkit.attribute.Attribute.SCALE);
        if (attribute == null || mob.isInsideVehicle() || !mob.getPassengers().isEmpty()) return;
        double old = attribute.getBaseValue();
        if (scale > old) {
            var current = mob.getBoundingBox();
            var at = mob.getLocation();
            var world = at.getWorld();
            double ratio = scale / old;
            double halfX = current.getWidthX() * ratio / 2, halfZ = current.getWidthZ() * ratio / 2;
            int left = (int)Math.floor(at.getX()-halfX), right = (int)Math.floor(at.getX()+halfX);
            int near = (int)Math.floor(at.getZ()-halfZ), far = (int)Math.floor(at.getZ()+halfZ);
            int floor = at.getBlockY(), ceiling = (int)Math.floor(at.getY()+current.getHeight()*ratio);
            if (floor < world.getMinHeight() || ceiling >= world.getMaxHeight()
                || (right-left+1L)*(far-near+1L)*(ceiling-floor+1L) > 48) return;
            for (int x = left; x <= right; x++) for (int z = near; z <= far; z++) {
                if (!world.isChunkLoaded(x >> 4,z >> 4)) return;
                for (int y = floor; y <= ceiling; y++) if (!world.getBlockAt(x,y,z).isPassable()) return;
            }
        }
        attribute.setBaseValue(scale);
    }

}
