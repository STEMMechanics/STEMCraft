package dev.stemcraft;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.internal.InstanceHolder;
import dev.stemcraft.service.AuditServiceImpl;
import dev.stemcraft.service.ConfigServiceImpl;
import dev.stemcraft.service.CoordinateBarServiceImpl;
import dev.stemcraft.service.DatabaseServiceImpl;
import dev.stemcraft.service.DebugServiceImpl;
import dev.stemcraft.service.EventServiceImpl;
import dev.stemcraft.service.HologramServiceImpl;
import dev.stemcraft.service.GiftServiceImpl;
import dev.stemcraft.service.ItemServiceImpl;
import dev.stemcraft.service.ImageMapServiceImpl;
import dev.stemcraft.service.LocaleServiceImpl;
import dev.stemcraft.service.MotdServiceImpl;
import dev.stemcraft.service.PlaceholderServiceImpl;
import dev.stemcraft.service.PlacedObjectServiceImpl;
import dev.stemcraft.service.ProfanityFilterServiceImpl;
import dev.stemcraft.service.ProtectionServiceImpl;
import dev.stemcraft.service.PlayerServiceImpl;
import dev.stemcraft.service.PlayerStatsServiceImpl;
import dev.stemcraft.service.PlayerProfileServiceImpl;
import dev.stemcraft.service.PlayerResetServiceImpl;
import dev.stemcraft.service.PunishmentServiceImpl;
import dev.stemcraft.service.RecipeServiceImpl;
import dev.stemcraft.service.RegionServiceImpl;
import dev.stemcraft.service.DialogServiceImpl;
import dev.stemcraft.api.service.comet.CometService;
import dev.stemcraft.api.service.ability.ItemAbilityService;
import dev.stemcraft.api.service.condition.ConditionService;
import dev.stemcraft.api.service.contentpack.ContentPackService;
import dev.stemcraft.api.service.distance.DistanceDifficultyService;
import dev.stemcraft.api.service.itemeditor.ItemEditorService;
import dev.stemcraft.api.service.loot.LootService;
import dev.stemcraft.api.service.mailbox.MailboxService;
import dev.stemcraft.service.rules.RulesServiceImpl;
import dev.stemcraft.service.resourcepack.ResourcePackServiceImpl;
import dev.stemcraft.service.SelectionServiceImpl;
import dev.stemcraft.service.SaveServiceImpl;
import dev.stemcraft.service.TaskServiceImpl;
import dev.stemcraft.service.WebServiceImpl;
import dev.stemcraft.service.command.CommandServiceImpl;
import dev.stemcraft.service.message.MessageServiceImpl;
import dev.stemcraft.service.minigame.MiniGameServiceImpl;
import dev.stemcraft.service.tabcompletion.TabCompleteServiceImpl;
import dev.stemcraft.service.world.WorldServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class STEMCraftAPIImplTest {
    private static final List<String> SERVICE_ACCESSOR_NAMES = List.of(
        "audit",
        "contentPacks",
        "comets",
        "commands",
        "debug",
        "coordinateBar",
        "config",
        "conditions",
        "database",
        "distanceDifficulty",
        "dialogs",
        "editorWeb",
        "events",
        "gifts",
        "holograms",
        "imageMaps",
        "itemAbilities",
        "itemEditor",
        "items",
        "locales",
        "loot",
        "mailboxes",
        "messages",
        "minigames",
        "motd",
        "placedObjects",
        "players",
        "placeholders",
        "protections",
        "profanityFilter",
        "punishments",
        "playerStats",
        "playerProfiles",
        "playerResets",
        "resourcePacks",
        "recipes",
        "saves",
        "selections",
        "stemBot",
        "regions",
        "rules",
        "tabComplete",
        "tasks",
        "web",
        "workshops",
        "worlds",
        "worldGeneration"
    );

    private STEMCraft plugin;
    private STEMCraftAPIImpl api;
    private File dataFolder;
    private Map<String, Object> expectedDelegates;

    @BeforeEach
    void setUp() {
        plugin = mock(STEMCraft.class);
        api = new STEMCraftAPIImpl(plugin);
        dataFolder = new File("build/tmp/tests/stemcraft-api");

        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.isMaintenanceMode()).thenReturn(true);

        AuditServiceImpl audit = mock(AuditServiceImpl.class);
        CometService comets = mock(CometService.class);
        CommandServiceImpl commands = mock(CommandServiceImpl.class);
        DebugServiceImpl debug = mock(DebugServiceImpl.class);
        CoordinateBarServiceImpl coordinateBar = mock(CoordinateBarServiceImpl.class);
        ConfigServiceImpl config = mock(ConfigServiceImpl.class);
        DatabaseServiceImpl database = mock(DatabaseServiceImpl.class);
        DialogServiceImpl dialogs = mock(DialogServiceImpl.class);
        EventServiceImpl events = mock(EventServiceImpl.class);
        GiftServiceImpl gifts = mock(GiftServiceImpl.class);
        HologramServiceImpl holograms = mock(HologramServiceImpl.class);
        ItemServiceImpl items = mock(ItemServiceImpl.class);
        ImageMapServiceImpl imageMaps = mock(ImageMapServiceImpl.class);
        LocaleServiceImpl locales = mock(LocaleServiceImpl.class);
        MailboxService mailboxes = mock(MailboxService.class);
        MessageServiceImpl messages = mock(MessageServiceImpl.class);
        MiniGameServiceImpl minigames = mock(MiniGameServiceImpl.class);
        MotdServiceImpl motd = mock(MotdServiceImpl.class);
        PlacedObjectServiceImpl placedObjects = mock(PlacedObjectServiceImpl.class);
        PlayerServiceImpl players = mock(PlayerServiceImpl.class);
        PlaceholderServiceImpl placeholders = mock(PlaceholderServiceImpl.class);
        ProtectionServiceImpl protections = mock(ProtectionServiceImpl.class);
        ProfanityFilterServiceImpl profanityFilter = mock(ProfanityFilterServiceImpl.class);
        PunishmentServiceImpl punishments = mock(PunishmentServiceImpl.class);
        PlayerStatsServiceImpl playerStats = mock(PlayerStatsServiceImpl.class);
        PlayerProfileServiceImpl playerProfiles = mock(PlayerProfileServiceImpl.class);
        PlayerResetServiceImpl playerResets = mock(PlayerResetServiceImpl.class);
        ResourcePackServiceImpl resourcePacks = mock(ResourcePackServiceImpl.class);
        RecipeServiceImpl recipes = mock(RecipeServiceImpl.class);
        SaveServiceImpl saves = mock(SaveServiceImpl.class);
        SelectionServiceImpl selections = mock(SelectionServiceImpl.class);
        RegionServiceImpl regions = mock(RegionServiceImpl.class);
        TabCompleteServiceImpl tabComplete = mock(TabCompleteServiceImpl.class);
        TaskServiceImpl tasks = mock(TaskServiceImpl.class);
        WebServiceImpl web = mock(WebServiceImpl.class);
        WorldServiceImpl worlds = mock(WorldServiceImpl.class);
        ContentPackService contentPacks = mock(ContentPackService.class);
        ConditionService conditions = mock(ConditionService.class);
        DistanceDifficultyService distanceDifficulty = mock(DistanceDifficultyService.class);
        dev.stemcraft.service.EditorWebServiceImpl editorWeb = mock(dev.stemcraft.service.EditorWebServiceImpl.class);
        LootService loot = mock(LootService.class);
        ItemAbilityService itemAbilities = mock(ItemAbilityService.class);
        ItemEditorService itemEditor = mock(ItemEditorService.class);

        when(plugin.audit()).thenReturn(audit);
        when(plugin.contentPacks()).thenReturn((dev.stemcraft.service.ContentPackServiceImpl) null);
        when(plugin.conditions()).thenReturn(null);
        when(plugin.comets()).thenReturn(comets);
        when(plugin.commands()).thenReturn(commands);
        when(plugin.debug()).thenReturn(debug);
        when(plugin.coordinateBar()).thenReturn(coordinateBar);
        when(plugin.config()).thenReturn(config);
        when(plugin.database()).thenReturn(database);
        when(plugin.dialogs()).thenReturn(dialogs);
        when(plugin.editorWeb()).thenReturn(editorWeb);
        when(plugin.events()).thenReturn(events);
        when(plugin.gifts()).thenReturn(gifts);
        when(plugin.holograms()).thenReturn(holograms);
        when(plugin.items()).thenReturn(items);
        when(plugin.imageMaps()).thenReturn(imageMaps);
        when(plugin.locales()).thenReturn(locales);
        when(plugin.mailboxes()).thenReturn(mailboxes);
        when(plugin.messages()).thenReturn(messages);
        when(plugin.minigames()).thenReturn(minigames);
        when(plugin.motd()).thenReturn(motd);
        when(plugin.placedObjects()).thenReturn(placedObjects);
        when(plugin.players()).thenReturn(players);
        when(plugin.placeholders()).thenReturn(placeholders);
        when(plugin.protections()).thenReturn(protections);
        when(plugin.profanityFilter()).thenReturn(profanityFilter);
        when(plugin.punishments()).thenReturn(punishments);
        when(plugin.playerStats()).thenReturn(playerStats);
        when(plugin.playerProfiles()).thenReturn(playerProfiles);
        when(plugin.playerResets()).thenReturn(playerResets);
        when(plugin.resourcePack()).thenReturn(resourcePacks);
        when(plugin.recipes()).thenReturn(recipes);
        when(plugin.saves()).thenReturn(saves);
        when(plugin.selections()).thenReturn(selections);
        when(plugin.regions()).thenReturn(regions);
        var rules = mock(RulesServiceImpl.class);
        when(plugin.rules()).thenReturn(rules);
        when(plugin.tabComplete()).thenReturn(tabComplete);
        when(plugin.tasks()).thenReturn(tasks);
        when(plugin.web()).thenReturn(web);
        when(plugin.worlds()).thenReturn(worlds);

        // These services are exposed through the API as interfaces. The plugin
        // getters are concrete implementation types, so the null stubs above
        // exercise the safe UNAVAILABLE fallback while the expected map below
        // verifies the accessor names are present.

        expectedDelegates = new LinkedHashMap<>();
        expectedDelegates.put("stemBot", dev.stemcraft.api.service.stembot.StemBotService.UNAVAILABLE);
        expectedDelegates.put("audit", audit);
        expectedDelegates.put("contentPacks", ContentPackService.UNAVAILABLE);
        expectedDelegates.put("comets", comets);
        expectedDelegates.put("commands", commands);
        expectedDelegates.put("debug", debug);
        expectedDelegates.put("coordinateBar", coordinateBar);
        expectedDelegates.put("config", config);
        expectedDelegates.put("conditions", ConditionService.UNAVAILABLE);
        expectedDelegates.put("database", database);
        expectedDelegates.put("distanceDifficulty", DistanceDifficultyService.UNAVAILABLE);
        expectedDelegates.put("dialogs", dialogs);
        expectedDelegates.put("editorWeb", editorWeb);
        expectedDelegates.put("events", events);
        expectedDelegates.put("gifts", gifts);
        expectedDelegates.put("holograms", holograms);
        expectedDelegates.put("items", items);
        expectedDelegates.put("imageMaps", imageMaps);
        expectedDelegates.put("itemAbilities", ItemAbilityService.UNAVAILABLE);
        expectedDelegates.put("itemEditor", ItemEditorService.UNAVAILABLE);
        expectedDelegates.put("locales", locales);
        expectedDelegates.put("loot", LootService.UNAVAILABLE);
        expectedDelegates.put("mailboxes", mailboxes);
        expectedDelegates.put("messages", messages);
        expectedDelegates.put("minigames", minigames);
        expectedDelegates.put("motd", motd);
        expectedDelegates.put("placedObjects", placedObjects);
        expectedDelegates.put("players", players);
        expectedDelegates.put("placeholders", placeholders);
        expectedDelegates.put("protections", protections);
        expectedDelegates.put("profanityFilter", profanityFilter);
        expectedDelegates.put("punishments", punishments);
        expectedDelegates.put("playerStats", playerStats);
        expectedDelegates.put("playerProfiles", playerProfiles);
        expectedDelegates.put("playerResets", playerResets);
        expectedDelegates.put("resourcePacks", resourcePacks);
        expectedDelegates.put("recipes", recipes);
        expectedDelegates.put("saves", saves);
        expectedDelegates.put("selections", selections);
        expectedDelegates.put("regions", regions);
        expectedDelegates.put("rules", rules);
        expectedDelegates.put("tabComplete", tabComplete);
        expectedDelegates.put("tasks", tasks);
        expectedDelegates.put("web", web);
        expectedDelegates.put("workshops", dev.stemcraft.api.service.workshop.WorkshopService.UNAVAILABLE);
        expectedDelegates.put("worlds", worlds);
        var worldGeneration = mock(dev.stemcraft.api.service.world.WorldGeneration.class);
        when(worlds.generator()).thenReturn(worldGeneration);
        expectedDelegates.put("worldGeneration", worldGeneration);
    }

    @AfterEach
    void tearDown() {
        InstanceHolder.set(null, null);
    }

    @Test
    void getVersionDelegatesToPluginStaticVersion() {
        try (MockedStatic<STEMCraft> stemCraft = mockStatic(STEMCraft.class)) {
            stemCraft.when(STEMCraft::getVersion).thenReturn("1.2.3-test");

            assertEquals("1.2.3-test", api.getVersion());
        }
    }

    @Test
    void parseMinecraftVersionReturnsMajorMinorPatchComponents() {
        assertArrayEquals(new int[] {1, 21, 11}, STEMCraft.parseMinecraftVersion("1.21.11"));
        assertArrayEquals(new int[] {26, 2, 0}, STEMCraft.parseMinecraftVersion("26.2"));
        assertArrayEquals(new int[] {26, 2, 0}, STEMCraft.parseMinecraftVersion("26.2.build.60-beta"));
    }

    @Test
    void parseMinecraftVersionDefaultsMissingOrInvalidComponentsToZero() {
        assertArrayEquals(new int[] {0, 0, 0}, STEMCraft.parseMinecraftVersion(null));
        assertArrayEquals(new int[] {0, 0, 0}, STEMCraft.parseMinecraftVersion(""));
        assertArrayEquals(new int[] {0, 0, 0}, STEMCraft.parseMinecraftVersion("release"));
    }

    @Test
    void minecraftVersionSupportStartsAt26_3() {
        assertFalse(STEMCraft.isMinecraftVersionSupported(new int[] {1, 21, 11}));
        assertFalse(STEMCraft.isMinecraftVersionSupported(new int[] {26, 2, 9}));
        assertTrue(STEMCraft.isMinecraftVersionSupported(new int[] {26, 3, 0}));
        assertTrue(STEMCraft.isMinecraftVersionSupported(new int[] {26, 3, 1}));
        assertTrue(STEMCraft.isMinecraftVersionSupported(new int[] {27, 0, 0}));
        int[] missingVersion = null;
        // Exercise the null-input contract despite static analysis knowing its result.
        //noinspection ConstantValue
        assertFalse(STEMCraft.isMinecraftVersionSupported(missingVersion));
    }

    @Test
    void getDataFolderDelegatesToPlugin() {
        assertSame(dataFolder, api.getDataFolder());
    }

    @Test
    void isMaintenanceModeDelegatesToPlugin() {
        assertTrue(api.isMaintenanceMode());
    }

    @ParameterizedTest
    @MethodSource("serviceAccessorNames")
    void serviceAccessorsDelegateToMatchingPluginImplementation(String methodName) throws Exception {
        Method method = STEMCraftAPIImpl.class.getMethod(methodName);

        assertSame(expectedDelegates.get(methodName), method.invoke(api));
    }

    @Test
    void serviceAccessorListMatchesApiInterface() {
        Set<String> expectedMethodNames = new HashSet<>(SERVICE_ACCESSOR_NAMES);
        Set<String> actualMethodNames = Stream.of(STEMCraftAPI.class.getDeclaredMethods())
            .filter(method -> !Modifier.isStatic(method.getModifiers()))
            .filter(method -> method.getParameterCount() == 0)
            .map(Method::getName)
            .filter(methodName -> !Set.of("getVersion", "getDataFolder", "isMaintenanceMode").contains(methodName))
            .collect(Collectors.toSet());

        assertEquals(actualMethodNames, expectedMethodNames);
    }

    @Test
    void optionalStemBotServiceUsesAvailableFeature() {
        assertFalse(api.stemBot().available());
        var bot=mock(dev.stemcraft.feature.StemBotFeature.class);
        when(plugin.stemBot()).thenReturn(bot);
        assertSame(bot,api.stemBot());
    }

    @Test
    void unavailableWorkshopFeatureUsesSafeService() {
        var workshops = mock(dev.stemcraft.api.service.workshop.WorkshopService.class);
        when(plugin.workshops()).thenReturn(workshops);
        when(workshops.isAvailable()).thenReturn(false);

        assertSame(dev.stemcraft.api.service.workshop.WorkshopService.UNAVAILABLE, api.workshops());
    }

    @Test
    void staticApiAccessorReturnsHeldInstance() {
        InstanceHolder.set(api, plugin);

        assertSame(api, STEMCraftAPI.api());
    }

    private static Stream<String> serviceAccessorNames() {
        return SERVICE_ACCESSOR_NAMES.stream();
    }
}
