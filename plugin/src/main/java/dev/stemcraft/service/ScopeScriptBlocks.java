package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptHat;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import dev.stemcraft.service.rules.MobScriptEvents;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.Mob;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.block.Block;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** ScriptBlocks attached to one named world, or to the entire server, by an enabled pack. */
public final class ScopeScriptBlocks implements EditorWebModule {
    static final String ID = "scope-scripts";
    static final String WORLD = "world";
    static final String SERVER = "server";
    static final String PLAYER = "player";
    private static final String FILE = "configs/scope-scripts.yml";
    private static final String FIELD = "blocks";
    private static final String ROOT = "scope-events";
    private static final String ROOT_CONTEXT = "SCOPE_SCRIPT";
    private static final String BODY_CONTEXT = "SCOPE_EVENT";
    private static final String JOIN = "player-joined-server";
    private static final String ENTER = "player-entered-world";
    private static final String LEAVE = "player-left-world";
    private static final String WALK = "player-walked";
    private static final String SUNRISE = "world-sunrise";
    private static final String SUNSET = "world-sunset";
    private static final String CLOCK_TASK = "scriptblocks:world-clock";
    private static final Map<String,String> WALK_VALUES = Map.of("player","player","from","previous location","to","new location");
    private static final String BLOCK_CLICK = "player-clicked-block";
    private static final String BLOCK_PLACE = "player-placed-block";
    private static final String MOB_INTERACT = "player-clicked-mob";
    private static final Map<String,String> BLOCK_VALUES = Map.of("player","player","block","block","location","location");
    private static final Set<String> PLAYER_EVENTS = Set.of(JOIN,ENTER,LEAVE,WALK,BLOCK_CLICK,BLOCK_PLACE,MOB_INTERACT);
    private static final int MAX_DEFINITIONS_PER_PACK = 24;
    private static final int MAX_BODY_BLOCKS = 24;
    private static final int MAX_RUNS_PER_EVENT = 32;
    private static final Gson JSON = new Gson();
    private static final List<ScriptHat> HATS = WorldInteractionScriptEvents.append(List.of(
        hat(JOIN,"when a player joins the server",Map.of("player","Player"),SERVER),
        hat(ENTER,"when a player enters a world",Map.of("player","Player"),SERVER,WORLD),
        hat(LEAVE,"when a player leaves a world",Map.of("player","Player"),SERVER,WORLD),
        hat(WALK,"when a player walks to another block",WALK_VALUES,SERVER,WORLD),
        hat(BLOCK_CLICK,"when a player right-clicks a block",BLOCK_VALUES,SERVER,WORLD,PLAYER),
        hat(BLOCK_PLACE,"when a player places a block",BLOCK_VALUES,SERVER,WORLD,PLAYER),
        hat(MOB_INTERACT,"when a player right-clicks a mob",Map.of("player","player","mob","mob","location","location"),
            SERVER,WORLD,PLAYER),
        hat(SUNRISE,"when the sun rises",Map.of("location","world spawn"),WORLD),
        hat(SUNSET,"when the sun sets",Map.of("location","world spawn"),WORLD),
        playerHat(JOIN,"joins the server"),
        playerHat(ENTER,"enters a world"),
        playerHat(LEAVE,"leaves a world"),
        new ScriptHat(WALK,"When"," walks to another block",BODY_CONTEXT,WALK_VALUES,Set.of(kind(PLAYER))),
        hat("mob-spawned","when a mob appears",Map.of("mob","Mob","location","Spawn location"),SERVER,WORLD),
        hat("mob-hurt","when a mob takes damage",Map.of("mob","Mob","damage","Damage","cause","Cause","damager","Attacker","location","Location"),SERVER,WORLD),
        hat("mob-attacked","when a mob attacks",Map.of("mob","Mob","target","Target","damage","Damage","location","Location"),SERVER,WORLD),
        hat("mob-shot-projectile","when a mob shoots",Map.of("mob","Mob","location","Location","target","Projectile"),SERVER,WORLD),
        hat("mob-died","when a mob dies",Map.of("mob","Mob","location","Death location","items","Drops"),SERVER,WORLD)
    ),BODY_CONTEXT);

    private final STEMCraft plugin;
    private final STEMCraftAPI api;
    private final Map<String,Definition> definitions = new LinkedHashMap<>();
    /** Each world script has an independent instance for each visitor, only for that visit. */
    private final Map<UUID,Map<String,ScriptBlocks.SharedSession>> visits = new LinkedHashMap<>();
    private final Map<UUID,ScriptWorldClock> clocks = new LinkedHashMap<>();
    private final Set<String> logged = new LinkedHashSet<>();
    private final List<Listener> listeners = new ArrayList<>();
    private AutoCloseable mobSubscription;
    private WorldInteractionScriptEvents interactionEvents;
    private ServerScriptEditor serverEditor;
    private PlayerScriptEditor playerEditor;
    private SharedPlayerScript sharedPlayerScript;
    private boolean running;

    ScopeScriptBlocks(STEMCraft plugin,STEMCraftAPI api) { this.plugin = plugin; this.api = api; }

    private record Definition(String scope,String pack,String file,String id,String name,String world,
                              List<?> blocks,Map<String,List<List<?>>> events,Map<String,Object> original) {
        String key() { return scope + "/" + pack + "/" + id; }
        Map<String,String> route() { return Map.of("scope",scope,"pack",pack,"script",id); }
    }

    private static ScriptHat hat(String id,String label,Map<String,String> values,String... scopes) {
        return new ScriptHat(id,label,"",BODY_CONTEXT,values,
            java.util.Arrays.stream(scopes).map(ScopeScriptBlocks::kind).collect(java.util.stream.Collectors.toUnmodifiableSet()));
    }

    private static ScriptHat playerHat(String id,String suffix) {
        return new ScriptHat(id,"When",suffix,BODY_CONTEXT,Map.of("player","player"),Set.of(kind(PLAYER)));
    }

    private static String kind(String scope) { return "minecraft:" + scope; }

    void enable() {
        if (plugin.contentPacks() == null) return;
        plugin.contentPacks().registerHandler(ID,this::reload,this::unload,this::validatePack);
        api.editorWeb().registerModule(this);
        serverEditor = new ServerScriptEditor(this);
        api.editorWeb().registerModule(serverEditor);
        sharedPlayerScript = new SharedPlayerScript(plugin,api);
        playerEditor = new PlayerScriptEditor(sharedPlayerScript);
        api.editorWeb().registerModule(playerEditor);
        listeners.add(api.events().register(PlayerJoinEvent.class,event -> {
            Player player = event.getPlayer();
            if (player.hasMetadata("NPC")) return;
            sharedPlayerScript.reset(player.getUniqueId());
            dispatch(JOIN,player.getWorld(),Map.of("player",player,"location",player.getLocation()));
            enter(player);
        },EventPriority.MONITOR,false));
        listeners.add(api.events().register(PlayerChangedWorldEvent.class,event -> {
            var player = event.getPlayer();
            if (player.hasMetadata("NPC")) return;
            leave(player,event.getFrom());
            enter(player);
        },EventPriority.MONITOR,false));
        listeners.add(api.events().register(PlayerQuitEvent.class,event -> {
            var player = event.getPlayer();
            leave(player,player.getWorld());
            sharedPlayerScript.reset(player.getUniqueId());
        },EventPriority.MONITOR,false));
        listeners.add(api.events().register(PlayerMoveEvent.class,this::walk,EventPriority.MONITOR,true));
        listeners.add(api.events().register(PlayerInteractEvent.class,event -> {
            if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getHand() == EquipmentSlot.HAND
                && event.useInteractedBlock() != org.bukkit.event.Event.Result.DENY)
                blockEvent(BLOCK_CLICK,event.getPlayer(),event.getClickedBlock());
        },EventPriority.MONITOR,true));
        listeners.add(api.events().register(BlockPlaceEvent.class,event -> {
            // Real Bukkit placements can be single or multi-block. Ignore synthetic protection probes.
            if (event.canBuild() && (event.getClass() == BlockPlaceEvent.class
                || event.getClass() == org.bukkit.event.block.BlockMultiPlaceEvent.class))
                blockEvent(BLOCK_PLACE,event.getPlayer(),event.getBlockPlaced());
        },EventPriority.MONITOR,true));
        listeners.add(api.events().register(PlayerInteractEntityEvent.class,event -> {
            var player = event.getPlayer();
            if (event.getHand() != EquipmentSlot.HAND || player.hasMetadata("NPC") ||
                !(event.getRightClicked() instanceof Mob mob) || mob.hasMetadata("NPC")) return;
            if (!hasPhysicalEvent(MOB_INTERACT)) return;
            var location = mob.getLocation();
            var name = mob.customName();
            dispatch(MOB_INTERACT,mob.getWorld(),Map.of("player",player,"mob",mob,"location",location,
                "mob-location",location,"mob-name",name == null ? mob.getName() :
                    net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(name),
                "mob-type",mob.getType().getKey().asString()));
        },EventPriority.MONITOR,true));
        listeners.add(api.events().register(WorldUnloadEvent.class,event -> clocks.remove(event.getWorld().getUID()),
            EventPriority.MONITOR,true));
        var dataFolder = plugin.getDataFolder();
        if (dataFolder != null && java.nio.file.Files.isDirectory(dataFolder.toPath().resolve("scriptblocks-floor")))
            Bukkit.getWorlds().forEach(world -> dev.stemcraft.service.rules.WorkshopFloor.recover(plugin,world));
        listeners.add(api.events().register(org.bukkit.event.world.ChunkLoadEvent.class,event ->
            dev.stemcraft.service.rules.WorkshopFloor.recoverChunk(plugin,event.getWorld(),event.getChunk().getX(),event.getChunk().getZ()),
            EventPriority.MONITOR,false));
        api.tasks().repeating(CLOCK_TASK,10L,10L,this::tickClocks);
        mobSubscription = MobScriptEvents.listen(this::mob);
        interactionEvents = new WorldInteractionScriptEvents(api,this::hasPhysicalEvent,this::dispatch);
        interactionEvents.enable(listeners);
    }

    void disable() {
        listeners.forEach(HandlerList::unregisterAll);
        listeners.clear();
        api.tasks().cancel(CLOCK_TASK);
        if (interactionEvents != null) interactionEvents.disable();
        api.editorWeb().unregisterModule(this);
        if (serverEditor != null) api.editorWeb().unregisterModule(serverEditor);
        if (playerEditor != null) {
            api.editorWeb().unregisterModule(playerEditor);
            playerEditor = null;
        }
        if (sharedPlayerScript != null) {
            sharedPlayerScript.close();
            sharedPlayerScript = null;
        }
        if (mobSubscription != null) {
            try { mobSubscription.close(); }
            catch (Exception failure) { plugin.getLogger().warning("Could not detach world mob scripts: " + failure.getMessage()); }
        }
        definitions.clear();
        visits.clear();
        clocks.clear();
        logged.clear();
    }

    private void enter(Player player) {
        if (player.hasMetadata("NPC")) return;
        dispatch(ENTER,player.getWorld(),Map.of("player",player,"location",player.getLocation()));
    }

    private void leave(Player player,World formerWorld) {
        if (player.hasMetadata("NPC")) return;
        try {
            dispatch(LEAVE,formerWorld,Map.of("player",player));
        } finally {
            visits.remove(player.getUniqueId());
        }
    }

    private void walk(PlayerMoveEvent event) {
        var player = event.getPlayer();
        var from = event.getFrom();
        var to = event.getTo();
        if (event instanceof PlayerTeleportEvent || to == null || !event.hasChangedBlock()
            || !from.getWorld().equals(to.getWorld()) || player.hasMetadata("NPC")) return;
        if (!hasWorldOrServerEvent(WALK) && !sharedPlayerScript.hasEvent(WALK)) return;
        dispatch(WALK,to.getWorld(),Map.of("player",player,"from",from.clone(),"to",to.clone(),"location",to.clone()));
    }

    private boolean hasPhysicalEvent(String name) {
        return hasWorldOrServerEvent(name) || sharedPlayerScript != null && sharedPlayerScript.hasEvent(name);
    }

    private static boolean isPlayerEvent(String name) {
        return PLAYER_EVENTS.contains(name) || WorldInteractionScriptEvents.NAMES.contains(name);
    }

    private void blockEvent(String event,Player player,Block block) {
        if (block == null || player.hasMetadata("NPC") || !hasPhysicalEvent(event)) return;
        var location = block.getLocation();
        dispatch(event,block.getWorld(),Map.of("player",player,"block",block,"location",location,"block-location",location));
    }

    private boolean hasWorldOrServerEvent(String name) {
        return definitions.values().stream().anyMatch(definition -> definition.events().containsKey(name));
    }

    private void tickClocks() {
        if (!hasWorldOrServerEvent(SUNRISE) && !hasWorldOrServerEvent(SUNSET)) {
            clocks.clear();
            return;
        }
        for (World world : Bukkit.getWorlds()) {
            var clock = clocks.computeIfAbsent(world.getUID(),ignored -> new ScriptWorldClock());
            for (var crossing : clock.advance(world.getFullTime())) {
                dispatch(crossing == ScriptWorldClock.Crossing.DAWN ? SUNRISE : SUNSET,world,Map.of("location",world.getSpawnLocation()));
            }
        }
    }

    private void mob(MobScriptEvents.Signal signal) {
        Location location = signal.location();
        World world = location == null ? signal.mob().getWorld() : location.getWorld();
        if (world == null) return;
        Map<String,Object> values = new LinkedHashMap<>();
        values.put("mob",signal.mob());
        values.put("mob-name",signal.mob().getName());
        values.put("mob-type",signal.mob().getType().getKey().asString());
        if (location != null) {
            values.put("mob-location",location.clone());
            values.put("location",location.clone());
        }
        Player player = signal.other() instanceof Player other ? other :
            "mob-died".equals(signal.event()) ? signal.mob().getKiller() : null;
        if (player != null && player.isOnline()) values.put("player",player);
        if (signal.other() != null && "mob-hurt".equals(signal.event())) values.put("damager",signal.other());
        if (signal.other() != null && Set.of("mob-attacked","mob-shot-projectile").contains(signal.event())) values.put("target",signal.other());
        if (signal.damage() != null) values.put("damage",signal.damage());
        if ("mob-died".equals(signal.event())) values.put("items",signal.drops());
        dispatch(signal.event(),world,values);
    }

    private void dispatch(String event,World world,Map<String,Object> data) {
        if (running) return;
        running = true;
        try {
            int limit = MAX_RUNS_PER_EVENT;
            scoped: for (Definition definition : List.copyOf(definitions.values())) {
                if (!matchesWorld(definition.world(),world.getName(),world.getKey().asString())) continue;
                for (List<?> program : definition.events().getOrDefault(event,List.of())) {
                    if (--limit < 0) break scoped;
                    try {
                        var blocks = api.rules().scriptBlocks();
                        var invocation = new ScriptEvent(context(definition,event),event,data);
                        if (WORLD.equals(definition.scope()) && isPlayerEvent(event) && data.get("player") instanceof Player player) {
                            var instances = visits.computeIfAbsent(player.getUniqueId(),ignored -> new LinkedHashMap<>());
                            instances.computeIfAbsent(definition.key(),ignored -> blocks.openSharedSession()).run(program,invocation);
                        } else {
                            blocks.runShared(program,invocation);
                        }
                    } catch (RuntimeException failure) {
                        String key = definition.key() + ":" + event;
                        if (logged.size() >= 128) logged.clear();
                        if (logged.add(key)) plugin.getLogger().warning("ScriptBlocks " + key + ": " + failure.getMessage());
                        break;
                    }
                }
            }
            // Shared player scripts use the same reentry guard as world/server scripts.
            if (sharedPlayerScript != null && isPlayerEvent(event) && data.get("player") instanceof Player player)
                sharedPlayerScript.dispatch(event,player,data);
        } finally { running = false; }
    }

    static boolean matchesWorld(String configured,String name,String key) {
        return configured == null || configured.equals(name) || configured.equals(key);
    }

    private static String section(String scope) { return scope + "-scripts"; }

    private List<String> validatePack(String pack) {
        try { load(pack); return List.of(); }
        catch (IllegalArgumentException invalid) { return List.of(invalid.getMessage()); }
    }

    private boolean reload(String pack) {
        var info = plugin.contentPacks().find(pack);
        if (info == null || !info.enabled()) { unload(pack); return true; }
        try {
            List<Definition> loaded = load(pack);
            unload(pack);
            loaded.forEach(d -> definitions.put(d.key(),d));
            return true;
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("[world and server scripts] " + invalid.getMessage());
            return false;
        }
    }

    private void unload(String pack) {
        var removed = definitions.values().stream().filter(d -> d.pack().equals(pack)).map(Definition::key).toList();
        removed.forEach(definitions::remove);
        visits.values().forEach(instances -> removed.forEach(instances::remove));
        logged.removeIf(key -> key.contains("/" + pack + "/"));
    }

    private List<Definition> load(String pack) {
        Map<String,Definition> loaded = new LinkedHashMap<>();
        for (var doc : plugin.contentPacks().documents(pack)) {
            String file = doc.packDirectory().toPath().relativize(doc.file().toPath()).toString().replace('\\','/');
            for (String scope : List.of(WORLD,SERVER)) {
                for (var row : ContentPackServiceImpl.configurationMap(doc.config(),section(scope)).entrySet()) {
                    if (!(row.getValue() instanceof Map<?,?> raw))
                        throw new IllegalArgumentException(file + ": " + row.getKey() + " must be a script definition.");
                    try {
                        Definition next = parse(scope,pack,file,row.getKey(),raw);
                        if (loaded.putIfAbsent(next.key(),next) != null)
                            throw new IllegalArgumentException("That script ID is already defined in this pack.");
                        if (loaded.size() > MAX_DEFINITIONS_PER_PACK)
                            throw new IllegalArgumentException("A pack supports up to 24 world/server scripts.");
                    } catch (IllegalArgumentException invalid) {
                        throw new IllegalArgumentException(file + ": " + row.getKey() + ": " + invalid.getMessage(),invalid);
                    }
                }
            }
        }
        return List.copyOf(loaded.values());
    }

    private Definition parse(String scope,String pack,String file,String id,Map<?,?> raw) {
        if (!id.matches("[a-z0-9][a-z0-9_-]{0,59}")) throw new IllegalArgumentException("Choose a valid script ID.");
        String name = required(raw.get("name"),"Name the script.",64);
        String world = WORLD.equals(scope) ? required(raw.get("world"),"Choose a world for this script.",100) : null;
        if (world != null && !world.matches("[a-zA-Z0-9_./:-]+")) throw new IllegalArgumentException("Choose a valid world name or ID.");
        Object rawBlocks = raw.containsKey(FIELD) ? raw.get(FIELD) : List.of();
        if (!(rawBlocks instanceof List<?> blocks)) throw new IllegalArgumentException("Choose a valid ScriptBlocks workspace.");
        Map<String,Object> original = new LinkedHashMap<>();
        raw.forEach((key,value) -> original.put(String.valueOf(key),value));
        Definition definition = new Definition(scope,pack,file,id,name,world,List.copyOf(blocks),
            readProgram(scope,blocks),original);
        definition.events().forEach((event,bodies) -> {
            for (List<?> body : bodies) api.rules().scriptBlocks().validateShared(body,context(definition,event),event);
        });
        return definition;
    }

    static Map<String,List<List<?>>> readProgram(String scope,List<?> blocks) {
        if (blocks.isEmpty()) return Map.of();
        if (blocks.size() != 1 || !(blocks.getFirst() instanceof Map<?,?> root) || !ROOT.equals(root.get("type")) ||
            !Set.of("type","children",ScriptWorkspaceNotes.KEY,ScriptWorkspaceLayout.KEY).containsAll(root.keySet()) || !(root.get("children") instanceof List<?> hats) || hats.size() > 8)
            throw new IllegalArgumentException("Put up to eight event blocks at the top of the script.");
        Map<String,List<List<?>>> program = new LinkedHashMap<>();
        int budget = MAX_BODY_BLOCKS - 1 - hats.size();
        for (Object raw : hats) {
            if (!(raw instanceof Map<?,?> hat) || !(hat.get("type") instanceof String event) ||
                !Set.of("type","children").containsAll(hat.keySet()) ||
                HATS.stream().noneMatch(s -> s.id().equals(event) && s.allowedKinds().contains(kind(scope))))
                throw new IllegalArgumentException("That event does not run in this scope.");
            Object children = hat.containsKey("children") ? hat.get("children") : List.of();
            if (!(children instanceof List<?> body)) throw new IllegalArgumentException("Choose a valid event body.");
            budget = checkBounds(body,budget,3);
            if (!body.isEmpty()) program.computeIfAbsent(event,key -> new ArrayList<>()).add(List.copyOf(body));
        }
        program.replaceAll((key,value) -> List.copyOf(value));
        return Map.copyOf(program);
    }

    private static int checkBounds(List<?> program,int budget,int depth) {
        if (depth > 6) throw new IllegalArgumentException("Use no more than six levels of blocks.");
        for (Object raw : program) {
            if (--budget < 0 || !(raw instanceof Map<?,?> node)) throw new IllegalArgumentException("Use no more than 24 blocks.");
            if (node.get("children") instanceof List<?> children && !children.isEmpty())
                budget = checkBounds(children,budget,depth+1);
            if (node.get("otherwise") instanceof List<?> children && !children.isEmpty())
                budget = checkBounds(children,budget,depth+1);
        }
        return budget;
    }

    static Set<String> playerEventCapabilities(String event) {
        return switch (event) {
            case LEAVE -> Set.of("player");
            case WALK -> Set.of("player","location","from","to");
            case WorldInteractionScriptEvents.OPEN -> Set.of("player","block","location","opened-container");
            case WorldInteractionScriptEvents.STEP,
                WorldInteractionScriptEvents.BELL, WorldInteractionScriptEvents.LAND, BLOCK_CLICK, BLOCK_PLACE ->
                Set.of("player","block","location");
            case MOB_INTERACT -> Set.of("player","mob","location");
            default -> Set.of("player","location");
        };
    }

    private static ScriptContext context(Definition definition,String event) {
        Set<String> values = event == null ? Set.of("player","mob","block","location","from","to") :
            isPlayerEvent(event) ? playerEventCapabilities(event) : switch (event) {
                case SUNRISE, SUNSET -> Set.of("location");
                case WorldInteractionScriptEvents.EXPLODE -> Set.of("location","blocks");
                case "mob-hurt" -> Set.of("mob","location","damager","damage","cause");
                case "mob-attacked" -> Set.of("mob","location","target","damage");
                case "mob-died" -> Set.of("mob","location","items");
                case "mob-shot-projectile" -> Set.of("mob","location","target");
                default -> Set.of("mob","location");
            };
        return new ScriptContext(kind(definition.scope()),definition.key(),values);
    }

    private WebViewField workspace(Definition definition) {
        return workspace(api,definition.scope(),context(definition,null),definition.blocks());
    }

    static WebViewField workspace(STEMCraftAPI api,String scope,ScriptContext scopedContext,List<?> blocks) {
        var shared = api.rules().scriptBlocks();
        var catalogue = new ArrayList<>(shared.eventCatalogue(scopedContext,ROOT_CONTEXT,HATS.stream()
            .filter(hat -> hat.allowedKinds().contains(kind(scope))).toList()));
        catalogue.addAll(shared.sharedCatalogue(BODY_CONTEXT));
        return shared.workspace(FIELD,blocks,catalogue,Map.of("root-type",ROOT,"root-context",ROOT_CONTEXT,
            "root-default",Map.of("type",ROOT),"workspace-context",scopedContext,
            "reporters",shared.sharedReporters(),"max-blocks",MAX_BODY_BLOCKS,"max-depth",6));
    }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "World & server scripts"; }
    @Override public @NotNull String icon() { return "globe"; }
    @Override public @NotNull String description() { return "Run ScriptBlocks when something happens in one world or across the server."; }
    @Override public @NotNull String readPermission() { return "stemcraft.scopescripts.edit"; }
    @Override public @NotNull String writePermission() { return "stemcraft.scopescripts.publish"; }

    private record Surface(String module,String scope,String world) {
        String endpoint(String action) { return module.equals(ID) ? action : "scripts/" + action; }
        Map<String,String> listQuery() {
            if (module.equals(ID)) return Map.of();
            if (scope.equals(WORLD)) return Map.of("world",world,"section","scripts");
            return Map.of("section","scripts");
        }
        Map<String,String> recordQuery(Definition definition) {
            Map<String,String> query = new LinkedHashMap<>(listQuery());
            query.putAll(definition.route());
            if (world != null) query.put("world",world);
            return Map.copyOf(query);
        }
        Map<String,Object> request(Definition definition) {
            Map<String,Object> payload = new LinkedHashMap<>(definition.route());
            if (world != null) payload.put("view-world",world);
            return payload;
        }
    }

    private static final Surface LEGACY = new Surface(ID,"",null);
    private static final Surface SERVER_PAGE = new Surface(ServerScriptEditor.ID,SERVER,null);

    private static Surface worldPage(String world) { return new Surface("worlds",WORLD,world); }

    private static ScopeScriptBlocks service(STEMCraft plugin) { return plugin.itemAbilities().scopeScripts(); }

    public static WebView worldView(STEMCraft plugin,EditorWebContext context,WebServiceRequest request,String selectedWorldKey) {
        return service(plugin).viewFor(worldAccess(context),request,worldPage(selectedWorldKey));
    }

    public static EditorWebResponse worldHandle(STEMCraft plugin,EditorWebContext context,String path,WebServiceRequest request) {
        return service(plugin).handleFor(worldAccess(context),path,request,"worlds");
    }

    private static EditorWebContext worldAccess(EditorWebContext context) {
        return new EditorWebContext(context.token(),context.writable() && context.canWriteModule(ID),context.writableModules());
    }

    WebView serverView(EditorWebContext context,WebServiceRequest request) {
        return viewFor(context,request,SERVER_PAGE);
    }

    EditorWebResponse serverHandle(EditorWebContext context,String path,WebServiceRequest request) {
        return handleFor(context,path,request,ServerScriptEditor.ID);
    }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context,@NotNull WebServiceRequest request) {
        return viewFor(context,request,LEGACY);
    }

    private WebView viewFor(EditorWebContext context,WebServiceRequest request,Surface surface) {
        String id = request.queryParam("script");
        if (id == null || id.isBlank()) {
            List<WebViewItem> cards = definitions.values().stream().filter(d -> visibleOn(d,surface)).map(d -> new WebViewItem(
                d.key(),d.name(),(d.world() == null ? "Entire server" : "World: " + d.world()) + " · " + d.pack(),
                List.of(),WebViewButton.navigate(d.key(),"Open script",surface.recordQuery(d)))).toList();
            String subtitle = surface.world() == null ? description() : "Run scripts only in this world.";
            var view = new WebView(surface.module(),"Scripts",subtitle,context.writable(),List.of(new WebViewPanel("Scripts",1,
                List.of(new WebViewCards(cards,3,"No scripts in this scope yet.","Find a script")),List.of(),"")));
            if (!context.writable()) return view;
            return view.withTopbarActions(surface.equals(LEGACY)
                ? List.of(createAction(WORLD,surface),createAction(SERVER,surface)) : List.of(createAction(surface.scope(),surface)));
        }
        String scope = surface.equals(LEGACY) ? request.queryParam("scope") : surface.scope();
        Definition d = definitions.get(scope + "/" + request.queryParam("pack") + "/" + id);
        if (d == null || !visibleOn(d,surface)) return new WebView(surface.module(),"Script not found","",false,List.of(
            new WebViewSubview("",WebViewButton.navigate("back","All scripts",surface.listQuery())),
            new WebViewEmpty("This script is no longer available in this scope.")));
        var document = plugin.contentPacks().editorDocument(d.pack(),d.file());
        boolean writable = context.writable() && document != null;
        var fields = new ArrayList<WebViewField>();
        fields.add(WebViewField.text("name","Script name","",true,null).withValue(d.name()));
        if (d.world() != null && surface.equals(LEGACY)) fields.add(worldPicker(d.world()));
        fields.add(workspace(d));
        Map<String,Object> requestBody = surface.request(d);
        if (writable) requestBody.put("revision",document.revision());
        var buttons = writable ? List.of(
            new WebViewButton("request","save-script","Save script","primary",surface.endpoint("save"),"POST",requestBody,
                Map.of(),null,Map.of()),
            new WebViewButton("request","delete-script","Remove script","danger",surface.endpoint("delete"),"POST",requestBody,
                Map.of(),null,Map.of("query",surface.listQuery()),"Remove this script?")) : List.<WebViewButton>of();
        return new WebView(surface.module(),d.name(),d.world() == null ? "Runs across the server." : "Runs only in " + d.world() + ".",
            writable,List.of(new WebViewSubview("",WebViewButton.navigate("back","All scripts",surface.listQuery())),
                new WebViewForm("scope-script-form",fields,List.of(),buttons,1,"fields",false,"")));
    }

    private static boolean visibleOn(Definition definition,Surface surface) {
        return (surface.scope().isEmpty() || surface.scope().equals(definition.scope())) &&
            (surface.world() == null || sameWorld(definition.world(),surface.world()));
    }

    private static boolean sameWorld(String configured,String expected) {
        if (expected.equals(configured)) return true;
        return Bukkit.getWorlds().stream().anyMatch(world -> matchesWorld(expected,world.getName(),world.getKey().asString()) &&
            configured != null && matchesWorld(configured,world.getName(),world.getKey().asString()));
    }

    private WebViewButton createAction(String scope,Surface surface) {
        List<WebViewOption> packs = plugin.contentPacks().packs().stream().filter(p -> p.enabled() && p.valid())
            .map(p -> new WebViewOption(p.id(),p.id())).toList();
        var fields = new ArrayList<WebViewField>();
        fields.add(WebViewField.text("name","Name your script","For example: Welcome players",true,null));
        fields.add(new WebViewField("select","pack","Enabled pack",
            packs.isEmpty() ? "" : packs.getFirst().value(),"",true,null,packs));
        var payload = new LinkedHashMap<String,Object>();
        payload.put("scope",scope);
        if (WORLD.equals(scope)) {
            if (surface.world() == null) fields.add(worldPicker(""));
            else payload.put("view-world",surface.world());
        }
        return WebViewButton.dialog("new-"+scope,"New "+scope+" script","primary",surface.endpoint("create"),payload,
            new WebViewDialog("Create a "+scope+" script","Create script",fields,1,List.of()));
    }

    private static WebViewField worldPicker(String selected) {
        var worlds = new LinkedHashMap<String,String>();
        for (World world : Bukkit.getWorlds()) {
            String key = world.getKey().asString();
            worlds.put(key,world.getName());
            if (world.getName().equals(selected)) selected = key;
        }
        if (!selected.isBlank()) worlds.putIfAbsent(selected,selected + " (not loaded)");
        return new WebViewField("select","world","Minecraft world",
            selected.isBlank() && !worlds.isEmpty() ? worlds.keySet().iterator().next() : selected,"",true,null,
            worlds.entrySet().stream().map(e -> new WebViewOption(e.getKey(),e.getValue())).toList());
    }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context,@NotNull String path,
                                                        @NotNull WebServiceRequest request) {
        return handleFor(context,path,request,ID);
    }

    private EditorWebResponse handleFor(EditorWebContext context,String path,WebServiceRequest request,String module) {
        if (!context.writable()) return reply(403,"This link is read-only.");
        if (!"POST".equalsIgnoreCase(request.method())) return reply(405,"Method not allowed.");
        if (request.body().length > 128_000) return reply(413,"This script is too large.");
        if (!module.equals(ID) && !path.startsWith("/scripts/")) return reply(404,"Not found.");
        String action = module.equals(ID) ? path : path.substring("/scripts".length());
        try {
            Map<?,?> body = JSON.fromJson(request.bodyAsString(),Map.class);
            if (body == null) return reply(400,"Open a script first.");
            Surface surface = module.equals(ID) ? LEGACY : module.equals(ServerScriptEditor.ID) ? SERVER_PAGE :
                worldPage(required(body.get("view-world"),"Open a world before editing its scripts.",100));
            String scope = surface.equals(LEGACY) ? required(body.get("scope"),"Choose world or server.",12) : surface.scope();
            if (!Set.of(WORLD,SERVER).contains(scope)) return reply(400,"Choose world or server.");
            String pack = required(body.get("pack"),"Choose an enabled pack.",64);
            var info = plugin.contentPacks().find(pack);
            if (info == null || !info.enabled() || !info.valid()) return reply(400,"Choose an enabled pack.");
            if ("/create".equals(action)) {
                String name = required(body.get("name"),"Name your script.",64);
                String id = EditorSlugs.packId(name);
                if (definitions.containsKey(scope + "/" + pack + "/" + id)) return reply(409,"That script name already exists.");
                var initial = new LinkedHashMap<String,Object>();
                initial.put("name",name);
                if (WORLD.equals(scope)) initial.put("world",surface.world() == null ? body.get("world") : surface.world());
                var def = parse(scope,pack,FILE,id,initial);
                var doc = plugin.contentPacks().editorDocument(pack,FILE);
                if (doc == null) doc = plugin.contentPacks().createEditorDocument(pack,FILE,section(scope) + ": {}\n");
                if (doc == null) return reply(409,"Could not create the script file in this pack.");
                return save(def,doc.revision(),false,surface);
            }
            String id = required(body.get("script"),"Open a script first.",60);
            Definition existing = definitions.get(scope + "/" + pack + "/" + id);
            if (existing == null || !visibleOn(existing,surface)) return reply(404,"This script is no longer available in this scope.");
            String revision = required(body.get("revision"),"Reload this script before saving.",160);
            if ("/delete".equals(action)) return save(existing,revision,true,surface);
            if (!"/save".equals(action)) return reply(404,"Not found.");
            if (!(body.get("fields") instanceof Map<?,?> fields)) return reply(400,"Choose the script details.");
            var candidate = new LinkedHashMap<>(existing.original());
            for (String key : List.of("name",FIELD)) if (fields.containsKey(key)) candidate.put(key,fields.get(key));
            if (fields.containsKey(FIELD)) {
                ScriptWorkspaceNotes.fromWorkspace(fields.get(FIELD));
                ScriptWorkspaceLayout.fromWorkspace(fields.get(FIELD));
            }
            if (surface.equals(LEGACY) && fields.containsKey("world")) candidate.put("world",fields.get("world"));
            return save(parse(scope,pack,existing.file(),id,candidate),revision,false,surface);
        } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) { return reply(400,invalid.getMessage()); }
    }

    private EditorWebResponse save(Definition def,String revision,boolean remove,Surface surface) {
        var result = plugin.contentPacks().saveEditorValue(def.pack(),def.file(),section(def.scope()) + "." + def.id(),
            remove ? null : def.original(),revision);
        if (!result.success()) return reply(409,result.message());
        return new EditorWebResponse(200,"application/json; charset=utf-8",JSON.toJson(
            Map.of("message",remove ? "Removed script." : "Saved script.","editorQuery",
                remove ? surface.listQuery() : surface.recordQuery(def))));
    }

    private static String required(Object value,String message,int max) {
        if (!(value instanceof String name) || name.isBlank() || name.length() > max) throw new IllegalArgumentException(message);
        return name.strip();
    }

    private static EditorWebResponse reply(int status,String message) {
        return new EditorWebResponse(status,"text/plain; charset=utf-8",message == null ? "Could not save the script." : message);
    }
}
