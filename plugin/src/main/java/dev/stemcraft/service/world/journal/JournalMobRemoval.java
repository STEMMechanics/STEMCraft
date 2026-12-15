package dev.stemcraft.service.world.journal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Pig;
import org.bukkit.event.entity.CreatureSpawnEvent;

/** Exact one-entity removal, never a respawn or a type/location search. All methods are main-thread only. */
final class JournalMobRemoval {
    private static final long LIFETIME=30_000;
    private static final int MAX_WITNESSES=128;
    record Witness(UUID world,UUID entity,String kind,String cause,long time,String digest) {}
    private final LinkedHashMap<UUID,Witness> witnesses=new LinkedHashMap<>();
    private record Pending(org.bukkit.entity.Entity entity,String cause,long time,int tick) {}
    private final LinkedHashMap<UUID,Pending> pending=new LinkedHashMap<>();

    void observe(CreatureSpawnEvent event) {
        if (event.isCancelled() || !Bukkit.isPrimaryThread()) return;
        if (event.getSpawnReason()!=CreatureSpawnEvent.SpawnReason.SPAWNER_EGG
            && event.getSpawnReason()!=CreatureSpawnEvent.SpawnReason.COMMAND) return;
        var entity=event.getEntity();
        if (fingerprint(entity,false)==null) return;
        long now=System.currentTimeMillis();
        int tick=Bukkit.getCurrentTick();
        pending.values().removeIf(p -> p.tick()!=tick);
        if (pending.size()>=MAX_WITNESSES) pending.pollFirstEntry();
        pending.put(entity.getUniqueId(),new Pending(entity,event.getSpawnReason().name(),now,tick));
    }

    void added(org.bukkit.entity.Entity entity) {
        var candidate=pending.remove(entity.getUniqueId());
        if (candidate==null || candidate.tick()!=Bukkit.getCurrentTick() || candidate.entity()!=entity) return;
        String digest=fingerprint(entity,false);
        if (digest==null) return;
        long now=System.currentTimeMillis();
        witnesses.values().removeIf(seen -> now-seen.time()>LIFETIME);
        if (witnesses.size()>=MAX_WITNESSES) witnesses.pollFirstEntry();
        witnesses.put(entity.getUniqueId(),new Witness(entity.getWorld().getUID(),entity.getUniqueId(),
            entity.getType().getKey().toString(),candidate.cause(),candidate.time(),digest));
    }

    Witness match(World world,JournalEntityAudit.Entry spawn) {
        var witness=witnesses.get(spawn.entity());
        long now=System.currentTimeMillis();
        if (witness==null || now<witness.time() || now-witness.time()>LIFETIME || !witness.world().equals(world.getUID())
            || !spawn.action().equals("entity-spawn") || !spawn.kind().equals(witness.kind()) || !spawn.cause().equals(witness.cause())
            || Math.abs(spawn.time()-witness.time())>1_000) return null;
        var entity=Bukkit.getEntity(witness.entity());
        if (entity==null || !entity.getWorld().getUID().equals(witness.world())
            || entity.getLocation().getBlockX()!=spawn.x() || entity.getLocation().getBlockY()!=spawn.y()
            || entity.getLocation().getBlockZ()!=spawn.z()
            || !witness.digest().equals(fingerprint(entity,true))) return null;
        return witness;
    }

    void forget(UUID id) { pending.remove(id); witnesses.remove(id); }
    void forgetWorld(UUID id) {
        pending.values().removeIf(entry -> entry.entity().getWorld().getUID().equals(id));
        witnesses.values().removeIf(w -> w.world().equals(id));
    }
    void clear() { pending.clear(); witnesses.clear(); }

    private static String fingerprint(org.bukkit.entity.Entity entity,boolean requireLive) {
        try {
            if (!(entity instanceof Animals animal) || !(entity instanceof Cow || entity instanceof Pig)
                || animal.getType()!=org.bukkit.entity.EntityType.COW && animal.getType()!=org.bukkit.entity.EntityType.PIG
                || requireLive && (!animal.isValid() || animal.isDead())
                || !animal.isAdult() || animal.getAge()!=0 || animal.getLoveModeTicks()!=0 || animal.customName()!=null
                || !animal.getPersistentDataContainer().isEmpty() || !animal.getScoreboardTags().isEmpty()
                || animal.isLeashed() || animal.isInsideVehicle() || !animal.getPassengers().isEmpty()
                || animal.isInvulnerable() || animal.isSilent() || animal.isGlowing() || animal.getFireTicks()>0
                || !animal.hasAI() || !animal.hasGravity() || !animal.isPersistent()
                || !animal.getActivePotionEffects().isEmpty()
                || animal instanceof Pig pig && pig.hasSaddle()) return null;
            var maxHealth=animal.getAttribute(Attribute.MAX_HEALTH);
            if (maxHealth==null || animal.getHealth()!=maxHealth.getValue()) return null;
            // The snapshot is only compared and hashed. No raw NBT is retained or applied.
            var snapshot=animal.createSnapshot();
            String data=snapshot==null ? null : snapshot.getAsString();
            if (data==null || data.isEmpty() || data.length()>8_192) return null;
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(stableState(data,animal instanceof Pig).getBytes(StandardCharsets.UTF_8)));
        } catch (RuntimeException | LinkageError | NoSuchAlgorithmException unsupported) {
            return null;
        }
    }
    /** Canonicalize only the audited resting-tick bookkeeping of ordinary cows/pigs on Paper 26.3. */
    private static final String COW_SPEED="{base:0.20000000298023224d,id:\"minecraft:movement_speed\"}";

    private static final String PIG_SPEED="{base:0.25d,id:\"minecraft:movement_speed\"}";

    private static String restingAttributes(String value,boolean pig) {
        // Paper's first AI tick can insert an unmodified default movement-speed attribute.
        // Individual serialized attribute values (including all modifiers) are retained.
        if (!value.startsWith("[{") || !value.endsWith("}]")) return value;
        var entries=new java.util.ArrayList<String>();
        int begin=1, depth=0;
        char quote=0;
        boolean escaped=false;
        for (int i=1;i<value.length();i++) {
            char c=value.charAt(i);
            if (quote!=0) {
                if (escaped) escaped=false;
                else if (c==92) escaped=true;
                else if (c==quote) quote=0;
            } else if (c==34 || c==39) quote=c;
            else if (c=='{' || c=='[') depth++;
            else if (c=='}' || c==']' && i<value.length()-1) depth--;
            else if (depth==0 && (c==',' || c==']')) {
                String entry=value.substring(begin,i);
                if (!entry.startsWith("{") || !entry.endsWith("}")) return value;
                entries.add(entry);
                begin=i+1;
            }
            if (depth<0 || depth>32) return value;
        }
        if (quote!=0 || depth!=0 || begin!=value.length()) return value;
        String defaultSpeed=pig ? PIG_SPEED : COW_SPEED;
        if (java.util.Collections.frequency(entries,defaultSpeed)==1) entries.remove(defaultSpeed);
        entries.sort(String::compareTo);
        return "["+String.join(",",entries)+"]";
    }

    static String stableState(String data) { return stableState(data,false); }

    static String stableState(String data,boolean pig) {
        if (data.length()<2 || data.charAt(0)!='{' || data.charAt(data.length()-1)!='}')
            throw new IllegalArgumentException("Malformed entity snapshot.");
        var result=new StringBuilder(data.length());
        var found=new java.util.HashSet<String>();
        int begin=1,depth=0;
        char quote=0;
        boolean escaped=false;
        for (int i=1;i<data.length();i++) {
            char c=data.charAt(i);
            if (quote!=0) {
                if (escaped) escaped=false;
                else if (c==92) escaped=true;
                else if (c==quote) quote=0;
                continue;
            }
            if (c==34 || c==39) { quote=c; continue; }
            if (depth==0 && (c==',' || i==data.length()-1 && c=='}')) {
                String entry=data.substring(begin,i);
                int colon=entry.indexOf(':');
                if (colon<1) throw new IllegalArgumentException("Missing snapshot field.");
                String key=entry.substring(0,colon);
                if (!found.add(key)) throw new IllegalArgumentException("Duplicate snapshot field.");
                String value=entry.substring(colon+1);
                if (key.equals("Spigot.ticksLived") && value.matches("[0-9]{1,10}")
                    || key.equals("OnGround") && value.matches("[01]b")
                    || key.equals("Motion") && (value.equals("[0.0d,0.0d,0.0d]")
                        || value.equals("[0.0d,-0.0784000015258789d,0.0d]"))) {
                    begin=i+1; continue;
                }
                if (key.equals("attributes")) result.append(key).append(':').append(restingAttributes(value,pig));
                else result.append(entry);
                result.append(',');
                begin=i+1;
                continue;
            }
            if (c=='{' || c=='[') depth++;
            if (c=='}' || c==']') depth--;
            if (depth<0 || depth>32) throw new IllegalArgumentException("Unsupported entity snapshot nesting.");
        }
        if (quote!=0 || depth!=0 || begin!=data.length())
            throw new IllegalArgumentException("Incomplete entity snapshot.");
        return result.toString();
    }
}
