package dev.stemcraft.service.world.journal;

import io.papermc.paper.entity.CollarColorable;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Goat;
import org.bukkit.entity.Horse;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Item;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Short-lived proof of a killed mob and its original, still uncollected drops. */
final class JournalMobDeath {
    private static final NamespacedKey LOOT=new NamespacedKey("stemcraft","journal_mob_loot");
    private static final int LIMIT=128, TTL=2400, MAX_LOOT=16;
    private record Alive(EntitySnapshot snapshot,Location at,int tick,UUID killer,String damageType,List<String> gear,Pet pet,Passive passive,CreeperState creeper) {}
    record Pet(UUID owner,DyeColor collar,boolean sitting,Component name,NamespacedKey variant,
               NamespacedKey sound,boolean ai,double health) {}
    record Passive(int age,boolean ageLocked,boolean canBreed,Component name,boolean ai,double health,GoatTraits goat,NamespacedKey frog,
                   SheepTraits sheep,PandaTraits panda,HorseTraits horse) {}
    record HorseTraits(UUID owner,Horse.Color colour,Horse.Style style,int temper,int maxTemper,
                       double jump,double speed,double maxHealth) {}
    record PandaTraits(org.bukkit.entity.Panda.Gene main,org.bukkit.entity.Panda.Gene hidden) {}
    record SheepTraits(DyeColor colour,boolean sheared) {}
    record GoatTraits(boolean leftHorn,boolean rightHorn,boolean screaming) {}
    record CreeperState(boolean powered,int maxFuse,int fuse,int radius,Component name,boolean ai,double health) {}
    record Loot(UUID entity,String item) {}
    record Orb(UUID entity,int value,int count) {}
    record Ready(UUID mob,EntitySnapshot snapshot,Location at,List<Loot> loot,List<Orb> orbs,Pet pet,Passive passive,CreeperState creeper) {}
    private record Mark(UUID mob,String bytes) {}
    private static final class Death {
        final Alive alive;
        final int tick, itemCount, xp;
        final UUID killer;
        boolean accepted;
        final List<Loot> loot=new ArrayList<>();
        final List<Orb> orbs=new ArrayList<>();
        Death(Alive alive,int tick,int itemCount,int xp,UUID killer) {
            this.alive=alive; this.tick=tick; this.itemCount=itemCount; this.xp=xp; this.killer=killer;
        }
    }
    private final Map<UUID,Alive> snapshots=new HashMap<>();
    private final Map<UUID,Death> deaths=new HashMap<>();
    private final Map<String,Mark> markers=new HashMap<>();

    void damage(EntityDamageEvent event,int tick) {
        UUID id=event.getEntity().getUniqueId();
        snapshots.remove(id);
        if (!(event.getEntity() instanceof Mob mob)
            || event.getFinalDamage()<mob.getHealth() || mob.getHealth()<=0
            || !(event.getDamageSource().getCausingEntity() instanceof Player killer)) return;
        try {
            Pet pet=null;
            if (mob instanceof Wolf || mob instanceof Cat) {
                pet=petState(mob);
                if (pet==null) return;
            }
            CreeperState creeper=null;
            if (mob instanceof Creeper c) {
                creeper=creeperState(c);
                if (creeper==null) return;
            }
            boolean ordinaryPassive=ordinaryPassive(mob);
            Passive passive=ordinaryPassive ? passiveState(mob) : null;
            if (ordinaryPassive && passive==null) return;
            List<String> gear=eligibleGear(mob);
            if (gear==null) return;
            snapshots.values().removeIf(a -> a.tick()!=tick);
            if (snapshots.size()>=LIMIT) return;
            EntitySnapshot snapshot=mob.createSnapshot();
            String data=snapshot==null ? null : snapshot.getAsString();
            if (data!=null && !data.isEmpty() && data.length()<=8192)
                snapshots.put(id,new Alive(snapshot,mob.getLocation(),tick,killer.getUniqueId(),
                    event.getDamageSource().getDamageType().getKey().toString(),gear,pet,passive,creeper));
        } catch (RuntimeException | LinkageError unsupported) {
            // Leave the death searchable, but do not infer an inventory or snapshot.
        }
    }

    // Only ordinary mobs with no relationships or plugin-owned state. Other death events remain searchable.
    private static List<String> eligibleGear(Mob mob) {
        boolean hostile=switch(mob.getType()) {
            case ZOMBIE,HUSK,SKELETON,STRAY -> true;
            default -> false;
        };
        if (!hostile && switch(mob.getType()) {
            case COW,PIG,SHEEP,CHICKEN,RABBIT,MOOSHROOM,GOAT,FROG,PANDA,HORSE,DONKEY,MULE,WOLF,CAT,CREEPER -> false;
            default -> true;
        }) return null;
        if (mob.isInsideVehicle() || !mob.getPassengers().isEmpty() || mob.isLeashed()
            || !mob.getPersistentDataContainer().isEmpty() || !mob.getActivePotionEffects().isEmpty()
            || !mob.getScoreboardTags().isEmpty()) return null;
        if (mob instanceof org.bukkit.entity.Steerable ride && ride.hasSaddle()) return null;
        if (mob instanceof Zombie zombie && (!zombie.isAdult() || zombie.isConverting())) return null;
        if (mob instanceof org.bukkit.entity.Skeleton skeleton && skeleton.isConverting()) return null;
        var equipment=mob.getEquipment();
        if (equipment==null) return hostile ? null : List.of();
        var gear=new ArrayList<String>();
        for (var slot:EquipmentSlot.values()) {
            var item=equipment.getItem(slot);
            if (item==null || item.getType().isAir()) continue;
            if (!hostile || item.getAmount()!=1 || item.hasItemMeta() || !allowedGear(slot,item.getType())) return null;
            gear.add(bytes(item));
        }
        return List.copyOf(gear);
    }

    /** Verify pet identity independently of the opaque snapshot before any loot can be reclaimed. */
    static Pet petState(Mob mob) {
        if (!(mob instanceof Tameable tame) || !tame.isTamed() || !tame.isAdult()
            || tame.getOwnerUniqueId()==null || tame.getTarget()!=null
            || !(mob instanceof CollarColorable collar) || !(mob instanceof Sittable sittable)) return null;
        NamespacedKey variant;
        NamespacedKey sound;
        if (mob instanceof Wolf wolf && !wolf.isAngry()) {
            variant=wolf.getVariant().getKey();
            sound=wolf.getSoundVariant().getKey();
        } else if (mob instanceof Cat cat && !cat.isLyingDown() && !cat.isHeadUp()) {
            variant=cat.getCatType().getKey();
            sound=cat.getSoundVariant().getKey();
        } else return null;
        if (!variant.getNamespace().equals("minecraft") || !sound.getNamespace().equals("minecraft")) return null;
        return new Pet(tame.getOwnerUniqueId(),collar.getCollarColor(),sittable.isSitting(),mob.customName(),
            variant,sound,mob.hasAI(),mob.getHealth());
    }

    private static boolean ordinaryPassive(Mob mob) {
        return switch(mob.getType()) {
            case COW,PIG,SHEEP,CHICKEN,RABBIT,MOOSHROOM,GOAT,FROG,PANDA,HORSE,DONKEY,MULE -> true;
            default -> false;
        };
    }

    /** Check the original age and species-specific traits independently of the native snapshot. */
    static Passive passiveState(Mob mob) {
        if (!ordinaryPassive(mob) || !(mob instanceof Ageable ageable)) return null;
        GoatTraits traits=null;
        if (mob instanceof Goat goat) {
            if (goat.getTarget()!=null || goat.getLoveModeTicks()!=0) return null;
            traits=new GoatTraits(goat.hasLeftHorn(),goat.hasRightHorn(),goat.isScreaming());
        }
        NamespacedKey variant=null;
        if (mob instanceof org.bukkit.entity.Frog frog) {
            if (frog.getTarget()!=null || frog.getTongueTarget()!=null || frog.getLoveModeTicks()!=0 || !frog.isAdult()) return null;
            variant=frog.getVariant().getKey();
            if (!variant.getNamespace().equals("minecraft")) return null;
        }
        PandaTraits genes=null;
        if (mob instanceof org.bukkit.entity.Panda panda) {
            if (!panda.isAdult() || panda.getTarget()!=null || panda.getLoveModeTicks()!=0
                || panda.isSitting() || panda.isOnBack() || panda.isEating() || panda.isRolling()
                || panda.isSneezing() || panda.isScared() || panda.getUnhappyTicks()!=0
                || panda.getSneezeTicks()!=0 || panda.getEatingTicks()!=0) return null;
            genes=new PandaTraits(panda.getMainGene(),panda.getHiddenGene());
        }
        HorseTraits mount=null;
        if (mob instanceof org.bukkit.entity.AbstractHorse horse) {
            if (horse instanceof org.bukkit.entity.ChestedHorse pack && pack.isCarryingChest()) return null;
            if (!horse.isAdult() || !horse.isTamed() || horse.getOwnerUniqueId()==null || mob.getTarget()!=null
                || horse.getLoveModeTicks()!=0 || horse.isEating() || horse.isEatingGrass() || horse.isRearing()
                || !horse.getInventory().isEmpty() || !horse.getInventory().getViewers().isEmpty()) return null;
            var speed=horse.getAttribute(Attribute.MOVEMENT_SPEED);
            var health=horse.getAttribute(Attribute.MAX_HEALTH);
            if (speed==null || health==null) return null;
            mount=new HorseTraits(horse.getOwnerUniqueId(),horse instanceof Horse h ? h.getColor() : null,
                horse instanceof Horse h ? h.getStyle() : null,horse.getDomestication(),
                horse.getMaxDomestication(),horse.getJumpStrength(),speed.getValue(),health.getValue());
        }
        var fleece=mob instanceof org.bukkit.entity.Sheep sheep ? new SheepTraits(sheep.getColor(),sheep.isSheared()) : null;
        int age=ageable.getAge();
        // For these passive mobs, Paper defines breeding readiness as an age of zero.
        return new Passive(age,ageable.getAgeLock(),age==0,mob.customName(),mob.hasAI(),mob.getHealth(),traits,variant,fleece,genes,mount);
    }

    /** Recreate no pending fuse or custom blast configuration, and separately attest the charge bit. */
    static CreeperState creeperState(Creeper creeper) {
        int max=creeper.getMaxFuseTicks(), fuse=creeper.getFuseTicks(), radius=creeper.getExplosionRadius();
        if (creeper.isIgnited() || creeper.getIgniter()!=null || creeper.getTarget()!=null
            || fuse!=0 || max!=30 || radius!=3) return null;
        return new CreeperState(creeper.isPowered(),max,fuse,radius,creeper.customName(),creeper.hasAI(),creeper.getHealth());
    }

    private static boolean allowedGear(EquipmentSlot slot,Material material) {
        return switch(slot) {
            case HAND,OFF_HAND -> material==Material.IRON_SWORD || material==Material.IRON_SHOVEL || material==Material.BOW;
            case HEAD -> material==Material.IRON_HELMET || material==Material.CHAINMAIL_HELMET || material==Material.GOLDEN_HELMET;
            case CHEST -> material==Material.IRON_CHESTPLATE || material==Material.CHAINMAIL_CHESTPLATE || material==Material.GOLDEN_CHESTPLATE;
            case LEGS -> material==Material.IRON_LEGGINGS || material==Material.CHAINMAIL_LEGGINGS || material==Material.GOLDEN_LEGGINGS;
            case FEET -> material==Material.IRON_BOOTS || material==Material.CHAINMAIL_BOOTS || material==Material.GOLDEN_BOOTS;
            default -> false;
        };
    }

    /** One originally equipped stack must account for one actual drop; reject edits, absence, and quantity changes. */
    static boolean gearAccountedFor(List<String> gear,List<ItemStack> drops) {
        if (gear.isEmpty()) return true;
        var available=new HashMap<String,Integer>();
        for (var drop:drops) {
            if (!drop.getType().isAir() && !drop.hasItemMeta()) available.merge(bytes(drop),1,Integer::sum);
        }
        for (String stack:gear) {
            int count=available.getOrDefault(stack,0);
            if (count<1) return false;
            available.put(stack,count-1);
        }
        return true;
    }

    void markDeathLoot(EntityDeathEvent event,int tick) {
        UUID id=event.getEntity().getUniqueId();
        var alive=snapshots.remove(id);
        if (alive==null || alive.tick()!=tick || !(event.getDamageSource().getCausingEntity() instanceof Player player)
            || !player.getUniqueId().equals(alive.killer())
            || !event.getDamageSource().getDamageType().getKey().toString().equals(alive.damageType())
            || !event.getEntity().getWorld().equals(alive.at().getWorld())
            || event.getEntity().getLocation().distanceSquared(alive.at())>1.0) return;
        deaths.entrySet().removeIf(e -> expired(e.getValue().tick,tick));
        markers.values().removeIf(mark -> !deaths.containsKey(mark.mob()));
        int count=event.getDrops().size();
        int xp=event.getDroppedExp();
        if (deaths.size()>=LIMIT || count>MAX_LOOT || xp<0 || xp>32 || !gearAccountedFor(alive.gear(),event.getDrops())) return;
        var marked=new ArrayList<org.bukkit.inventory.ItemStack>();
        var pending=new HashMap<String,Mark>();
        for (var drop:event.getDrops()) {
            if (drop.getType().isAir() || drop.getAmount()<1 || drop.hasItemMeta()) return;
            String token=UUID.randomUUID().toString();
            var stack=drop.clone();
            if (!stack.editPersistentDataContainer(p -> p.set(LOOT,PersistentDataType.STRING,token))) return;
            pending.put(token,new Mark(id,bytes(drop)));
            marked.add(stack);
        }
        deaths.put(id,new Death(alive,tick,count,xp,player.getUniqueId()));
        markers.putAll(pending);
        for (int i=0;i<count;i++) event.getDrops().set(i,marked.get(i));
    }

    void finishDeath(EntityDeathEvent event) {
        var d=deaths.get(event.getEntity().getUniqueId());
        if (d==null) return;
        if (event.isCancelled() || d.xp!=event.getDroppedExp() || d.itemCount!=event.getDrops().size())
            deaths.remove(event.getEntity().getUniqueId());
        else d.accepted=true;
    }

    JournalSurvivalPickupAudit.Origin itemSpawn(ItemSpawnEvent event,int tick) {
        var entity=event.getEntity();
        var stack=entity.getItemStack();
        String token=stack.getPersistentDataContainer().get(LOOT,PersistentDataType.STRING);
        if (token==null) return null;
        var clean=stack.clone();
        if (!clean.editPersistentDataContainer(p -> p.remove(LOOT))) return null;
        entity.setItemStack(clean);
        var mark=markers.remove(token);
        if (mark==null) return null;
        var death=deaths.get(mark.mob());
        if (death==null || event.isCancelled() || death.tick!=tick || !death.alive.at().getWorld().equals(entity.getWorld())
            || !mark.bytes().equals(bytes(clean))) { deaths.remove(mark.mob()); return null; }
        death.loot.add(new Loot(entity.getUniqueId(),mark.bytes()));
        return death.accepted ? new JournalSurvivalPickupAudit.Origin(entity.getWorld().getUID(),entity.getUniqueId(),
            mark.bytes(),JournalSurvivalPickupAudit.DEATH_ACTION,"mob death "+mark.mob(),tick) : null;
    }

    void added(Entity entity,int tick) {
        if (!(entity instanceof ExperienceOrb orb) || orb.getSpawnReason()!=ExperienceOrb.SpawnReason.ENTITY_DEATH)
            return;
        var d=deaths.get(orb.getSourceEntityId());
        if (d==null || expired(d.tick,tick)) return;
        if (!d.killer.equals(orb.getTriggerEntityId()) || !orb.getWorld().equals(d.alive.at().getWorld())
            || d.alive.at().distanceSquared(orb.getLocation())>4 || d.orbs.size()>=32 || orb.getCount()!=1) {
            deaths.remove(orb.getSourceEntityId()); return;
        }
        d.orbs.add(new Orb(orb.getUniqueId(),orb.getExperience(),orb.getCount()));
    }

    void invalidate(UUID id) {
        deaths.values().removeIf(d -> d.loot.stream().anyMatch(item -> item.entity().equals(id))
            || d.orbs.stream().anyMatch(orb -> orb.entity().equals(id)));
    }
    void consume(UUID id) { deaths.remove(id); }
    void forgetWorld(UUID world) {
        snapshots.values().removeIf(p -> world.equals(p.at().getWorld().getUID()));
        deaths.values().removeIf(p -> world.equals(p.alive.at().getWorld().getUID()));
        markers.values().removeIf(p -> !deaths.containsKey(p.mob()));
    }
    void clear() { snapshots.clear(); deaths.clear(); markers.clear(); }

    void restore(dev.stemcraft.api.STEMCraftAPI api,JournalStore store,World world,Ready proof,
                 long operation,String kind,String admin,UUID player,String mode) {
        var location=proof.at();
        var candidate=proof.snapshot().createEntity(world);
        if (!(candidate instanceof Mob mob) || candidate.isValid() || candidate.isDead()
            || candidate.getUniqueId().equals(proof.mob()) || candidate.collidesAt(location)
            || !candidate.getType().getKey().toString().equals(kind) || mob.getHealth()<=0)
            throw new IllegalArgumentException("The original spot is obstructed or the mob snapshot cannot be restored.");
        // Paper can omit the age lock from passive snapshots. Reinstate the recorded flag before spawn,
        // then check the complete state both here and again after other spawn handlers.
        if (mob instanceof Ageable ageable && proof.passive()!=null
            && (proof.passive().frog()!=null || proof.passive().panda()!=null || proof.passive().horse()!=null))
            ageable.setAgeLock(proof.passive().ageLocked());
        if (!samePet(proof,mob))
            throw new IllegalArgumentException("The pet snapshot did not preserve its verified owner, collar and state.");
        if (!samePassive(proof,mob))
            throw new IllegalArgumentException("The passive mob snapshot did not preserve its verified age and state.");
        if (!sameCreeper(proof,mob))
            throw new IllegalArgumentException("The creeper snapshot did not preserve its verified charge or idle fuse.");
        if (verifiedEntities(world,proof)==null) throw new IllegalArgumentException("The original loot or spawn spot changed.");
        UUID replacement=candidate.getUniqueId();
        var id=UUID.randomUUID();
        var empty=new JournalRollbackPlanner.Plan(List.of(),List.of(),Map.of());
        var evidence=proof.loot().stream().map(item -> new JournalRollbackIntents.Drop(item.entity(),
            location.getBlockX(),location.getBlockY(),location.getBlockZ(),Base64.getDecoder().decode(item.item()))).toList();
        var result=new JournalMobSettlement.Receipt[1];
        var durable=new JournalRollbackIntents(api,world.getUID(),
            (c,ignored) -> JournalMobSettlement.recordResult(c,store,result[0]),evidence,(c,ignored) -> {
            try (var statement=c.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_mob("
                    +"intent TEXT PRIMARY KEY,original TEXT NOT NULL,replacement TEXT NOT NULL,snapshot TEXT NOT NULL,"
                    +"location TEXT NOT NULL,orbs TEXT NOT NULL)");
            }
            try (var q=c.prepareStatement("INSERT INTO world_journal_recovery_mob VALUES(?,?,?,?,?,?)")) {
                q.setString(1,id.toString()); q.setString(2,proof.mob().toString()); q.setString(3,replacement.toString());
                q.setString(4,proof.snapshot().getAsString());
                q.setString(5,location.getX()+","+location.getY()+","+location.getZ()+","+location.getYaw()+","+location.getPitch());
                q.setString(6,proof.orbs().toString()); q.executeUpdate();
            }
        });
        durable.prepare(id,empty);
        consume(proof.mob()); // Never retry a partially completed spawn or loot removal.
        boolean spawned=candidate.spawnAt(location,org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM);
        if (!spawned || !candidate.isValid() || candidate.isDead() || !world.equals(candidate.getWorld())) {
            if (!spawned && !candidate.isValid() && Bukkit.getEntity(replacement)==null && verifiedEntities(world,proof)!=null) {
                world.save(true);
                if (Bukkit.getEntity(replacement)==null && verifiedEntities(world,proof)!=null)
                    JournalMobSettlement.attest(api,receipt(id,world,proof,replacement,JournalMobSettlement.State.CANCELLED,
                        operation,kind,admin,player,mode));
            }
            throw new IllegalStateException("The mob could not be spawned. No loot was changed. Review /world audit recovery.");
        }
        var originals=verifiedEntities(world,proof);
        if (originals==null || !samePet(proof,mob)) {
            candidate.remove();
            throw new IllegalStateException("The loot or pet changed during spawn. The recovery record remains; no loot was changed.");
        }
        if (!samePassive(proof,mob)) {
            candidate.remove();
            throw new IllegalStateException("The passive mob changed during spawn. The recovery record remains; no loot was changed.");
        }
        if (!sameCreeper(proof,mob)) {
            candidate.remove();
            throw new IllegalStateException("The creeper changed during spawn. The recovery record remains; no loot was changed.");
        }
        for (var original:originals) {
            original.remove();
            if (original.isValid() && !original.isDead())
                throw new IllegalStateException("Could not reclaim original mob loot. Review the recovery record.");
        }
        world.save(true);
        if (!candidate.isValid() || candidate.isDead() || !world.equals(candidate.getWorld()) || !samePet(proof,mob) || !samePassive(proof,mob) || !sameCreeper(proof,mob)
            || originals.stream().anyMatch(original -> original.isValid() && !original.isDead()))
            throw new IllegalStateException("The mob or loot changed while saving. Recovery stays locked.");
        result[0]=receipt(id,world,proof,replacement,JournalMobSettlement.State.SAVED,operation,kind,admin,player,mode);
        JournalMobSettlement.attest(api,result[0]);
        durable.finish(id,empty);
    }

    private static boolean samePet(Ready proof,Mob mob) {
        if (proof.pet()==null) return true;
        try {
            return proof.pet().equals(petState(mob)) && List.of().equals(eligibleGear(mob));
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    private static boolean samePassive(Ready proof,Mob mob) {
        if (proof.passive()==null) return true;
        try {
            return proof.passive().equals(passiveState(mob)) && List.of().equals(eligibleGear(mob));
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    private static boolean sameCreeper(Ready proof,Mob mob) {
        if (proof.creeper()==null) return true;
        try {
            return mob instanceof Creeper creeper && proof.creeper().equals(creeperState(creeper))
                && List.of().equals(eligibleGear(mob));
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    private static JournalMobSettlement.Receipt receipt(UUID id,World world,Ready proof,UUID replacement,
        JournalMobSettlement.State state,long operation,String kind,String actor,UUID player,String mode) {
        var at=proof.at();
        return new JournalMobSettlement.Receipt(id,world.getUID(),proof.mob(),replacement,state,System.currentTimeMillis(),
            at.getBlockX(),at.getBlockY(),at.getBlockZ(),kind,operation,actor,player,mode);
    }

    Ready match(World world,JournalEntityAudit.Entry row,int tick) {
        if (!row.action().equals("entity-death") || !row.world().equals(world.getUID())) return null;
        var d=deaths.get(row.entity());
        if (d==null || !d.accepted || expired(d.tick,tick) || !d.killer.equals(row.player())
            || !world.equals(d.alive.at().getWorld()) || d.loot.size()!=d.itemCount
            || d.orbs.stream().mapToInt(o -> o.count()*o.value()).sum()!=d.xp || Bukkit.getEntity(row.entity())!=null)
            return null;
        var result=new Ready(row.entity(),d.alive.snapshot(),d.alive.at().clone(),List.copyOf(d.loot),List.copyOf(d.orbs),d.alive.pet(),d.alive.passive(),d.alive.creeper());
        return verifiedEntities(world,result)==null ? null : result;
    }

    static List<Entity> verifiedEntities(World world,Ready proof) {
        var at=proof.at();
        int x=at.getBlockX(), y=at.getBlockY(), z=at.getBlockZ();
        if (!world.equals(at.getWorld()) || y<=world.getMinHeight() || y+1>=world.getMaxHeight()
            || !surroundingChunksLoaded(world,x,z) || !world.getWorldBorder().isInside(at)
            || !world.getBlockAt(x,y,z).getType().isAir() || !world.getBlockAt(x,y+1,z).getType().isAir()
            || !world.getBlockAt(x,y-1,z).getType().isSolid()) return null;
        var entities=new ArrayList<Entity>();
        for (var proofItem:proof.loot()) {
            if (!(Bukkit.getEntity(proofItem.entity()) instanceof Item item) || !live(world,item)
                || !bytes(item.getItemStack()).equals(proofItem.item())) return null;
            entities.add(item);
        }
        for (var proofOrb:proof.orbs()) {
            if (!(Bukkit.getEntity(proofOrb.entity()) instanceof ExperienceOrb orb) || !live(world,orb)
                || !proof.mob().equals(orb.getSourceEntityId()) || orb.getExperience()!=proofOrb.value()
                || orb.getCount()!=proofOrb.count()) return null;
            entities.add(orb);
        }
        return entities;
    }

    private static boolean surroundingChunksLoaded(World world,int x,int z) {
        for (int dx:new int[]{-1,1}) for (int dz:new int[]{-1,1})
            if (!world.isChunkLoaded((x+dx)>>4,(z+dz)>>4)) return false;
        return true;
    }
    private static boolean live(World world,Entity entity) {
        var at=entity.getLocation();
        return entity.isValid() && !entity.isDead() && world.equals(entity.getWorld())
            && world.isChunkLoaded(at.getBlockX()>>4,at.getBlockZ()>>4);
    }
    private static String bytes(org.bukkit.inventory.ItemStack stack) {
        return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }
    private static boolean expired(int first,int now) { return Integer.toUnsignedLong(now-first)>TTL; }
}
