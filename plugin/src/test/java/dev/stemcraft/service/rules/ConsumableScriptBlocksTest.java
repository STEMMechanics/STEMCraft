package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConsumableScriptBlocksTest {
    @Test
    void itemEventHeadingsUseOnlyChipsSuppliedByTheirEvents() {
        var catalogue = ConsumableScriptBlocks.catalogue("eats this item");
        var eventIds = List.of("when-started", "when-ended", "while-active", "on-walk", "on-damage",
            "on-explosion", "on-item-drops");
        for (String id : eventIds) {
            var event = catalogue.stream().filter(b -> id.equals(b.get("id"))).findFirst().orElseThrow();
            var chips = assertInstanceOf(Map.class, event.get("event-values"));
            var heading = assertInstanceOf(List.class, event.get("event-heading"));
            assertEquals("player", chips.get("player"));
            assertTrue(heading.contains("{player}"));
            for (Object part : heading) {
                String text = String.valueOf(part);
                if (text.startsWith("{"))
                    assertTrue(chips.containsKey(text.substring(1, text.length() - 1)), id + ": " + text);
            }
        }
        assertEquals(List.of("When", "{player}", "eats this item"),
            catalogue.stream().filter(b -> "when-started".equals(b.get("id"))).findFirst().orElseThrow().get("event-heading"));
    }

    @Test
    void serverPlayerListsCanBeEditedAndToldOncePerRecipient() {
        var messages = new ArrayList<String>();
        var warnings = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> nodes) { }
            public void mining(String owner, int seconds, List<RuleBlock> nodes) { }
            public Iterable<String> nearby(String owner, int radius) { return List.of(); }
            public Iterable<String> onlinePlayers() { return List.of("Alex","Blake","Casey"); }
            public String playerName(String player) { return player; }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { }
            public void message(String player, String text) { messages.add(player + ":" + text); }
            public void warning(String text) { warnings.add(text); }
        });
        var raw = List.of(
            Map.of("type","set-player-list","name","team","list",Map.of("kind","online-players")),
            Map.of("type","remove-player-from-list","name","team","player-name","alex"),
            Map.of("type","add-player-to-list","name","team","player-name","BLAKE"),
            Map.of("type","tell","recipients",Map.of("kind","list","name","team"),"message","Ready?"),
            Map.of("type","tell","recipients",Map.of("kind","player"),"message","You too!"));
        engine.run(ConsumableScriptBlocks.validate(raw),"Alex","Alex",false,ignored->{});
        assertEquals(List.of("Blake:Ready?","Casey:Ready?","Alex:You too!"),messages);

        var mixed = new RuleBlock("tell", Map.of("recipients",Map.of("kind","event-list","name","blocks"),
            "message","Hello"),List.of());
        var recipients = List.of(ConsumableScriptInterpreter.Entry.player("Casey"),
            ConsumableScriptInterpreter.Entry.<String>block("STONE"), ConsumableScriptInterpreter.Entry.player("Casey"));
        engine.runEvent(List.of(mixed,mixed),"Alex",Map.of("blocks",recipients));
        assertEquals(List.of("Casey:Hello","Casey:Hello"),messages.subList(3,5));
        assertEquals(1,warnings.size());
        assertTrue(ConsumableScriptBlocks.editor(null).attributes().get("$catalogue").contains("recipients"));
    }

    @Test
    void randomChanceRollsWithANumericVariableInSharedScripts() {
        var messages = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> nodes) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> nodes) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { return fail(); }
            public boolean hurt(String player) { return fail(); }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String text) { messages.add(text); }
            public void warning(String text) { fail(text); }
        });
        var chance = Map.of("op","random-chance","percent",Map.of("reporter","variable","name","odds"));
        var result = Map.of("type","if-expression","test",chance,
            "children",List.of(Map.of("type","tell","recipients",Map.of("kind","player"),"message","rolled")));
        var raw = List.of(
            result,
            Map.of("type","set-variable","variable-name","odds","variable-value",Map.of("kind","number","value",0)),
            result,
            Map.of("type","set-variable","variable-name","odds","variable-value",Map.of("kind","number","value",100)),
            result);
        engine.run(ConsumableScriptBlocks.validate(raw),"owner","owner",false,n -> fail());
        assertEquals(List.of("rolled"),messages);
    }

    @Test
    void roundTripsBothStacksAndPreservesExistingAbilities() {
        var original = Map.of("type", "title", "title", "Existing power");
        var item = new LinkedHashMap<String, Object>();
        item.put("abilities", Map.of("on-consume", List.of(original), "on-walk", List.of(original)));
        var blocks = List.of(Map.of("type","say","message","Ready",
            "unused",true), Map.of("type","repeat","seconds",30,"every",1,"children", List.of(
                Map.of("type","for-each-nearby-player","radius",5,"children",List.of(Map.of("type","heal","hearts",1))))),
            Map.of("type","on-mine","seconds",30,"children",List.of(Map.of("type","multiply-drops","factor",2))));
        ConsumableScriptBlocks.save(item, blocks);
        var field = ConsumableScriptBlocks.editor(item.get("abilities"));
        assertTrue(field.value().contains("for-each-player"));
        assertTrue(field.value().contains("multiply-drops"));
        assertTrue(item.toString().contains(ConsumableScriptBlocks.PROGRAM));
        ConsumableScriptBlocks.save(item, List.of());
        assertEquals(Map.of("on-consume", List.of(original), "on-walk", List.of(original)), item.get("abilities"));
    }

    @Test
    void oldEditorMarkerRemainsReadable() {
        var saved = Map.of("on-consume", List.of(Map.of("workshop-rule", true,
            "actions", List.of(Map.of("type", "rule-program", "blocks", ConsumableScriptBlocks.starter(ConsumableScriptBlocks.ORE))))));
        var field = ConsumableScriptBlocks.editor(saved);
        assertEquals("rule-script", field.name());
        assertTrue(field.value().contains("set-stack-amount"));
    }

    @Test
    void oldHatFiltersBecomeEquivalentLogicWithoutExposingHatFields() {
        var oldHat = new LinkedHashMap<String,Object>();
        oldHat.put("type", "when-block-break");
        oldHat.put("block", "#ore");
        oldHat.put("tool", "#pickaxe");
        oldHat.put("children", List.of(Map.of("type", "multiply-drops", "factor", 2)));
        var blocks = List.of(Map.of("type", "active-for", "seconds", 30, "children", List.of(oldHat)));
        var saved = Map.of("on-consume", List.of(Map.of("workshop-rule", true, "actions",
            List.of(Map.of("type", "rule-program", "blocks", blocks)))));
        var field = ConsumableScriptBlocks.editor(saved);
        var visual = new com.google.gson.Gson().fromJson(field.value(), Object.class);
        var hat = ConsumableScriptBlocks.validate(visual).getFirst().children().getFirst();
        assertEquals("on-item-drops",hat.type(),"Older hats open as the single supported drop hat");
        assertFalse(hat.args().containsKey("block"));
        assertFalse(hat.args().containsKey("tool"));
        var condition = (Map<?, ?>) hat.children().getFirst().args().get("test");
        assertTrue(ConsumableScriptBlocks.test(condition, "diamond_ore", "IRON_PICKAXE"));
        assertFalse(ConsumableScriptBlocks.test(condition, "gravel", "IRON_PICKAXE"));
        assertFalse(ConsumableScriptBlocks.test(condition, "diamond_ore", "IRON_SHOVEL"));
        assertEquals("multiply-drops", hat.children().getFirst().children().getFirst().type());
    }

    @Test
    void validatesNestingAndBoundsBeforeChangingAnItem() {
        var item = new LinkedHashMap<String, Object>();
        var invalid = List.of(Map.of("type", "multiply-drops", "factor", 3));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.save(item, invalid));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.save(item, List.of(Map.of("type", "bad"))));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.save(item,
            List.of(Map.of("type", "repeat", "seconds", 2, "every", 3, "children", List.of(Map.of("type","heal","hearts",1))))));
        assertTrue(item.isEmpty());
    }

    @Test
    void contextWarningDraftRoundTripsButStopsBeforeRunningAnyStack() {
        var raw = List.of(Map.of("type", "active-for", "seconds", 30, "children", List.of(
            Map.of("type","when-started","children",List.of(Map.of("type","say","message","Do not run"))),
            Map.of("type","while-active","every",1,"children",List.of(
                Map.of("type","if-player-hurt","children",List.of(Map.of("type","multiply-drops","factor",2))))))));
        var draft = new LinkedHashMap<String,Object>();
        ConsumableScriptBlocks.saveEditor(draft,raw,30);
        assertTrue(ConsumableScriptBlocks.editor(draft.get("abilities")).value().contains("multiply-drops"));
        var error = assertThrows(ConsumableScriptBlocks.InvalidContext.class, () -> ConsumableScriptBlocks.validate(raw));
        assertTrue(error.getMessage().contains("no block drops"));

        var profile = new ConsumableScriptProfile(null);
        var player = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        org.mockito.Mockito.when(player.isOnline()).thenReturn(true);
        profile.compile(new dev.stemcraft.api.service.rules.ConsumableScripts.Source(
            ConsumableScriptBlocks.PROGRAM, Map.of("blocks",raw))).run(player);
        org.mockito.Mockito.verify(player).sendMessage(net.kyori.adventure.text.Component.text(
            "ScriptBlocks stopped: " + error.getMessage()));
        org.mockito.Mockito.verify(player, org.mockito.Mockito.never())
            .sendActionBar(org.mockito.ArgumentMatchers.any(net.kyori.adventure.text.Component.class));
    }

    @Test
    void playerChecksCanRunInsideMiningWithoutLosingTheBrokenBlock() {
        var raw = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","while-active","every",1,"children",List.of()),
            Map.of("type","when-block-break","children",List.of(
                Map.of("type","if-player-hurt","children",List.of(
                    Map.of("type","multiply-drops","factor",2), Map.of("type","heal","hearts",1))))))));
        var hats = ConsumableScriptBlocks.validate(raw).getFirst().children();
        assertTrue(hats.getFirst().children().isEmpty());
        assertEquals("multiply-drops", hats.getLast().children().getFirst().children().getFirst().type());
    }

    @Test
    void playerListsAndHealthComparisonsUseTheCurrentLoopPlayer() {
        var saved = new LinkedHashMap<String,Object>();
        var starter = ConsumableScriptBlocks.starter(ConsumableScriptBlocks.AURA);
        ConsumableScriptBlocks.saveEditor(saved,starter,30);
        var editor = ConsumableScriptBlocks.editor(saved.get("abilities"));
        assertTrue(editor.value().contains("player-max-health"));
        assertTrue(editor.value().contains("set-player-list"));
        var timedBlocks = new ArrayList<RuleBlock>();
        var healed = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> blocks) {
                assertEquals(1,every);
                assertEquals(30,seconds);
                tick.addAll(blocks);
            }
            public void mining(String owner, int seconds, List<RuleBlock> blocks) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { return fail(); }
            public Iterable<String> playersNear(String owner, String target, Map<?,?> query) {
                assertEquals("owner",target);
                assertEquals(Map.of("kind","owner"),query.get("position"));
                assertEquals(true,query.get("exclude-owner"));
                return List.of("healthy","injured");
            }
            private final List<RuleBlock> tick = timedBlocks;
            public boolean hurt(String player) { return fail(); }
            public double health(String player) { return player.equals("healthy") ? 10 : 3.5; }
            public double maxHealth(String player) { return 10; }
            public void heal(String player, int hearts) { healed.add(player + ":" + hearts); }
            public void message(String player, String message) { fail(); }
        });
        engine.run(ConsumableScriptBlocks.validate(starter),"owner","owner",false,n -> fail());
        engine.run(timedBlocks,"owner","owner",false,n -> fail());
        assertEquals(List.of("injured:1"),healed);
        var noAssignment = timedBlocks.subList(1,timedBlocks.size());
        engine.run(noAssignment,"owner","owner",false,n -> fail());
        assertEquals(List.of("injured:1"),healed,"Named lists do not leak between event runs");
    }

    @Test
    void legacyHealthAndNearbyShortcutsReopenAsReusableBlocks() {
        var legacy = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","while-active","every",1,"children",List.of(
                Map.of("type","for-each-nearby-player","radius",5,"children",List.of(
                    Map.of("type","if-player-hurt","children",List.of(Map.of("type","heal","hearts",1))))))))));
        var item = new LinkedHashMap<String,Object>();
        ConsumableScriptBlocks.save(item,legacy);
        var json = ConsumableScriptBlocks.editor(item.get("abilities")).value();
        assertFalse(json.contains("if-player-hurt"));
        assertFalse(json.contains("for-each-nearby-player"));
        var editable = new com.google.gson.Gson().fromJson(json,Object.class);
        var loop = ConsumableScriptBlocks.validate(editable).getFirst().children().getFirst().children().getFirst();
        assertEquals("for-each-player",loop.type());
        assertEquals("number-compare",((Map<?,?>)loop.children().getFirst().args().get("test")).get("op"));
    }

    @Test
    void oneLoopHandlesEventBlocksAndItemStacksWithoutMixingTheirTypes() {
        Map<String,Object> scale = Map.of("type","scale-entry-count","factor",2);
        Map<String,Object> itemLoop = Map.of("type","for-each-player","list",Map.of("kind","event-list","name","items"),
            "children",List.of(Map.of("type","if-expression","test",Map.of("op","is","source","entry-material","value","cobblestone"),
                "children",List.of(scale))));
        Map<String,Object> blockLoop = Map.of("type","for-each-player","list",Map.of("kind","list","name","affected"),"children",List.of(
            Map.of("type","if-expression","test",Map.of("op","is","source","entry-material","value","stone"),
                "children",List.of(Map.of("type","say","message","Stone broke")))));
        var affected = Map.of("type","set-player-list","name","affected","list",Map.of("kind","event-list","name","blocks"));
        var program = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","on-explosion","children",List.of(affected,blockLoop)),
            Map.of("type","on-item-drops","children",List.of(itemLoop)))));
        var hats = ConsumableScriptBlocks.validate(program).getFirst().children();
        var effects = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> children) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> children) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { fail(); return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String message) { effects.add(player + ":" + message); }
        });
        engine.runEvent(hats.getFirst().children(),"owner",Map.of("blocks",List.of(
            ConsumableScriptInterpreter.Entry.block("stone"),ConsumableScriptInterpreter.Entry.block("dirt"))));
        engine.runEvent(hats.getLast().children(),"owner",Map.of("items",List.of(
            new ConsumableScriptInterpreter.Entry<>(null,"COBBLESTONE",() -> 5,n -> effects.add("scaled:"+n)),
            new ConsumableScriptInterpreter.Entry<>(null,"DIRT",() -> 3,n -> fail()))));
        assertEquals(List.of("owner:Stone broke","scaled:2"),effects);
        var wrong = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","on-explosion","children",List.of(itemLoop)))));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class, () -> ConsumableScriptBlocks.validate(wrong));
    }

    @Test
    void explicitStackAndBlockSocketsUseTheirBoundObjectAndKeepLegacyWorking() {
        var stackSize = Map.of("type","say","message",Map.of("kind","number","value",
            Map.of("reporter","entry-count","object","entry-item")));
        var stackMaterial = Map.of("type","say","message",Map.of("kind","text","value",
            Map.of("property","material-of","kind","entry-item")));
        var scale = Map.of("type","scale-entry-count","factor",2,"stack","entry-item");
        var inner = Map.of("type","for-each-player","list",Map.of("kind","event-list","name","items"),
            "children",List.of(stackMaterial,stackSize,scale,stackSize));
        var tree = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","on-item-drops","children",List.of(inner)))));
        var executable = ConsumableScriptBlocks.validate(tree).getFirst().children().getFirst().children();
        var output = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String p,int seconds,int every,List<RuleBlock> rules) { fail(); }
            public void mining(String p,int seconds,List<RuleBlock> rules) { fail(); }
            public Iterable<String> nearby(String p,int radius) { return List.of(); }
            public boolean hurt(String p) { return false; }
            public void heal(String p,int hearts) { fail(); }
            public void message(String p,String text) { output.add(text); }
        });
        var size = new java.util.concurrent.atomic.AtomicInteger(3);
        engine.runEvent(executable,"Owner",Map.of("items",List.of(new ConsumableScriptInterpreter.Entry<>(
            null,"COBBLESTONE",size::get,n -> size.updateAndGet(current -> current*n)))));
        assertEquals(List.of("minecraft:cobblestone","3","6"),output);
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.materialSource("entry-block",true));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,() -> ConsumableScriptBlocks.validate(List.of(
            Map.of("type","active-for","seconds",30,"children",List.of(
                Map.of("type","on-item-drops","children",List.of(stackSize)))))));
    }

    @Test
    void walkingCoordinatesAndCombatChipsComposeWithoutPresetActions() {
        var from=Map.of("kind","from");
        var offset=Map.of("kind","offset","base",from,"x",1,"y",0,"z",-1);
        var damager=Map.of("kind","damager");
        var raw=List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","on-walk","children",List.of(Map.of("type","if-expression",
                "test",Map.of("op","number-compare","relation","gt","left",Map.of("reporter","coordinate","axis","x","position",from),"right",5),
                "children",List.of(Map.of("type","plant-flower","flower","poppy","position",offset))))),
            Map.of("type","on-damage","children",List.of(Map.of("type","if-expression",
                "test",Map.of("op","entity-kind","entity",damager,"value","mob"),
                "children",List.of(Map.of("type","cancel-hit"),
                    Map.of("type","deal-damage","entity",damager,"hearts",Map.of("reporter","damage")))))))));
        var item = new LinkedHashMap<String,Object>();
        ConsumableScriptBlocks.saveEditor(item,raw,30);
        assertTrue(ConsumableScriptBlocks.editor(item.get("abilities")).value().contains("coordinate"));
        var hats = ConsumableScriptBlocks.validate(raw).getFirst().children();
        var flowers = new ArrayList<RulePositions.Point>();
        var effects = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> nodes) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> nodes) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { fail(); return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String message) { fail(); }
            public void plant(String owner,String flower,RulePositions.Point point) { assertEquals("poppy",flower); flowers.add(point); }
        });
        engine.runEvent(hats.getFirst().children(),"owner",new ConsumableScriptInterpreter.EventValues<>(
            Map.of(),new RulePositions.Point(6,64,3),null,null));
        engine.runEvent(hats.getFirst().children(),"owner",new ConsumableScriptInterpreter.EventValues<>(
            Map.of(),new RulePositions.Point(4,64,3),null,null));
        assertEquals(List.of(new RulePositions.Point(7,64,2)),flowers);
        for (String kind : List.of("player","mob")) engine.runEvent(hats.getLast().children(),"owner",
            new ConsumableScriptInterpreter.EventValues<>(Map.of(),null,null,new ConsumableScriptInterpreter.Damage(
                kind,2.5,()->effects.add("cancel"),hearts->effects.add("deal "+hearts))));
        assertEquals(List.of("cancel","deal 2.5"),effects);
        var wrong=List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","while-active","every",1,"children",hats.getLast().children().stream().map(RuleBlock::serialize).toList()))));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,() -> ConsumableScriptBlocks.validate(wrong));
    }

    @Test
    void comparesObjectNamesAndTypesAsText() {
        var test = Map.of("op","and",
            "left", Map.of("op","text-equals","left",Map.of("property","name","kind","block"),"right","iron_ore"),
            "right", Map.of("op","text-equals","left",Map.of("property","type","kind","block"),"right","block"));
        var hit = Map.of("op","and",
            "left", Map.of("op","text-equals","left",Map.of("property","type","kind","damager"),"right","mob"),
            "right", Map.of("op","text-equals","left",Map.of("property","name","kind","damager"),"right", "Bob"));
        var player = Map.of("op","text-equals","left",Map.of("property","name","kind","player"),"right","Demo");
        var body = List.of(Map.of("type","if-expression","test",test,"children",List.of(Map.of("type","say","message","ore"))));
        var hitBody = List.of(Map.of("type","if-expression","test",hit,"children",List.of(Map.of("type","say","message","mob"))));
        var playerBody = List.of(Map.of("type","if-expression","test",player,"children",List.of(Map.of("type","say","message","player"))));
        var raw = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","on-item-drops","children",body), Map.of("type","on-damage","children",hitBody),
            Map.of("type","when-started","children",playerBody))));
        var hats = ConsumableScriptBlocks.validate(raw).getFirst().children();
        var messages = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> nodes) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> nodes) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { fail(); return List.of(); }
            public boolean hurt(String name) { return false; }
            public void heal(String name, int hearts) { fail(); }
            public String playerName(String name) { return name; }
            public void message(String name, String text) { messages.add(text); }
        });
        for (String material : List.of("IRON_ORE", "GOLD_ORE"))
            engine.runEvent(hats.getFirst().children(),"Demo",Map.of(),material,"",ignored -> {});
        for (String kind : List.of("player","mob"))
            engine.runEvent(hats.get(1).children(),"Demo",new ConsumableScriptInterpreter.EventValues<>(
                Map.of(),null,null,new ConsumableScriptInterpreter.Damage(kind,"Bob",1,()->{},ignored->{})));
        engine.run(hats.getLast().children(),"Demo","Demo",false,ignored -> {});
        assertEquals(List.of("ore","mob","player"),messages);
        assertThrows(ConsumableScriptBlocks.InvalidContext.class, () -> ConsumableScriptBlocks.validate(List.of(
            Map.of("type","active-for","seconds",30,"children",List.of(Map.of("type","when-started","children",body))))));
    }

    @Test
    void sayReadsTypedValuesAndChecksEventContext() {
        var values = List.of("hello",
            Map.of("kind","object","value",Map.of("kind","tool","property","name")),
            Map.of("kind","text","value",Map.of("kind","block","property","name")),
            Map.of("kind","list-value","value",Map.of("kind","event-list","name","items")),
            Map.of("kind","number","value",Map.of("reporter","player-health")),
            Map.of("kind","condition","value",Map.of("op","number-compare","relation","lt","left",1,"right",2)));
        var statements = values.stream().map(v -> Map.of("type","say","message",v)).toList();
        var raw = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","on-item-drops","children",statements))));
        var hats = ConsumableScriptBlocks.validate(raw).getFirst().children();
        var messages = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner,int seconds,int every,List<RuleBlock> nodes) { fail(); }
            public void mining(String owner,int seconds,List<RuleBlock> nodes) { fail(); }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player,int hearts) { fail(); }
            public double health(String player) { return 7.5; }
            public void message(String player,String text) { messages.add(text); }
        });
        engine.runEvent(hats.getFirst().children(),"owner",Map.of("items",List.of(
            ConsumableScriptInterpreter.Entry.block("RAW_IRON"))),"IRON_ORE","IRON_PICKAXE",n -> {});
        assertEquals(List.of("hello","iron_pickaxe","iron_ore","[raw_iron]","7.5","true"), messages);
        var wrong = List.of(Map.of("type","active-for","seconds",30,"children",List.of(
            Map.of("type","when-started","children",List.of(statements.get(2))))));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,() -> ConsumableScriptBlocks.validate(wrong));
        var walk = List.of(Map.of("type","active-for","seconds",30,"children",List.of(Map.of("type","on-walk",
            "children",List.of(Map.of("type","say","message",Map.of("kind","position","value",Map.of("kind","from"))))))));
        engine.runEvent(ConsumableScriptBlocks.validate(walk).getFirst().children().getFirst().children(),"owner",
            new ConsumableScriptInterpreter.EventValues<>(Map.of(),new RulePositions.Point(1,64,3.5),null,null));
        assertEquals("x: 1, y: 64, z: 3.5",messages.getLast());
    }

    @Test
    void singularBlockChipMatchesCategoriesAndOldSingleEntryListsStillWork() {
        var comparison = Map.of("op","category","source","event-block","value","#ore");
        var check = Map.of("type","if-expression","test",comparison,"children",List.of(Map.of("type","multiply-drops","factor",2)));
        var oldLoop = Map.of("type","for-each-player","list",Map.of("kind","event-list","name","blocks"),
            "children",List.of(Map.of("type","say","message","Legacy break block")));
        var raw = List.of(Map.of("type","active-for","seconds",30,
            "children",List.of(Map.of("type","on-item-drops","children",List.of(check,oldLoop)))));
        var test = (Map<?,?>)ConsumableScriptBlocks.validate(raw).getFirst().children().getFirst().children().getFirst().args().get("test");
        assertTrue(ConsumableScriptBlocks.test(test,"diamond_ore","iron_pickaxe"));
        assertFalse(ConsumableScriptBlocks.test(test,"gravel","iron_shovel"));
        var wrong = List.of(Map.of("type","active-for","seconds",30,
            "children",List.of(Map.of("type","on-explosion","children",List.of(check)))));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,() -> ConsumableScriptBlocks.validate(wrong));
    }

    @Test
    void aCategoryIsNotAList() {
        assertThrows(IllegalArgumentException.class, () -> RuleListValues.normalize("#ore"));
        assertThrows(IllegalArgumentException.class, () -> RuleListValues.normalize(Map.of("kind","category","name","#ore")));
        assertThrows(IllegalArgumentException.class, () -> RuleListValues.normalize(Map.of("kind","event-list","name","#ore")));
    }

    @Test
    void minerStarterDoublesOnlyEligibleDropStacks() {
        var script = ConsumableScriptBlocks.starter(ConsumableScriptBlocks.ORE);
        var hat = ConsumableScriptBlocks.validate(script).getFirst().children().getFirst();
        assertEquals("on-item-drops",hat.type());
        var amounts = new ArrayList<Integer>();
        var drops = List.of(new ConsumableScriptInterpreter.Entry<String>(null,"FLINT",() -> 3,
            ignored -> fail("Legacy stack multiplier ran"),null,null,amounts::add));
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> children) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> children) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String message) { fail(); }
        });
        engine.runEvent(hat.children(),"owner",Map.of("items",drops),"gravel","iron_shovel",ignored -> fail("Legacy bulk multiplier ran"));
        engine.runEvent(hat.children(),"owner",Map.of("items",drops),"dirt","iron_shovel",ignored -> fail("Legacy bulk multiplier ran"));
        assertEquals(List.of(6),amounts);
    }

    @Test
    void blockBrokenUsesThePotionLifetimeAndMatchesExactBlocksOrCategories() {
        var starter = ConsumableScriptBlocks.starter(ConsumableScriptBlocks.ORE);
        var lifetime = starter.getFirst();
        lifetime.put("seconds", 35);
        @SuppressWarnings("unchecked")
        var hats = (List<Map<String,Object>>) lifetime.get("children");
        // Legacy packs used the bulk action under this older hat.
        var oldHat = hats.getFirst();
        oldHat.put("type","when-block-break");
        oldHat.put("tool", "#pickaxe");
        var guard = (Map<?,?>)((List<?>)oldHat.get("children")).getFirst();
        oldHat.put("children",List.of(Map.of("type","if-expression","test",guard.get("test"),
            "children",List.of(Map.of("type","multiply-drops","factor",2)))));
        var scheduled = new ArrayList<RuleBlock>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> nodes) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> nodes) { fail(); }
            public void mining(String owner, int seconds, String tool, List<RuleBlock> nodes) {
                assertEquals(35,seconds);
                assertEquals("#pickaxe",tool);
                scheduled.addAll(nodes);
            }
            public Iterable<String> nearby(String owner, int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String message) { fail(); }
        });
        engine.run(ConsumableScriptBlocks.validate(starter), "owner", "owner", false, value -> fail());
        var results = new ArrayList<Integer>();
        engine.run(scheduled,"owner","owner","gravel",results::add);
        engine.run(scheduled,"owner","owner","gold_ore",results::add);
        engine.run(scheduled,"owner","owner","dirt",results::add);
        assertEquals(List.of(2,2),results);
        assertTrue(ConsumableScriptBlocks.matches("#pickaxe","IRON_PICKAXE"));
        assertFalse(ConsumableScriptBlocks.matches("#pickaxe","IRON_SHOVEL"));
        var both = new RuleBlock("if-block-matches", Map.of("mode","all","matches",List.of("gold_ore","#ore")),
            scheduled.getFirst().children());
        engine.run(List.of(both),"owner","owner","stone",results::add);
        engine.run(List.of(both),"owner","owner","iron_ore",results::add);
        engine.run(List.of(both),"owner","owner","gold_ore",results::add);
        assertEquals(List.of(2,2,2),results);
    }

    @Test
    void makeCodeStyleLogicComposesReportersAndKeepsDurationOutsideTheScriptEditor() {
        var or = Map.of("op","or",
            "left", Map.of("op","and",
                "left",Map.of("op","is","source","block","value","gravel"),
                "right",Map.of("op","category","source","tool","value","#shovel")),
            "right",Map.of("op","category","source","block","value","#ore"));
        assertTrue(ConsumableScriptBlocks.test(or,"gravel","IRON_SHOVEL"));
        assertFalse(ConsumableScriptBlocks.test(or,"gravel","IRON_PICKAXE"));
        assertTrue(ConsumableScriptBlocks.test(or,"diamond_ore","IRON_PICKAXE"));
        assertFalse(ConsumableScriptBlocks.test(or,"stone","IRON_SHOVEL"));
        var item = new LinkedHashMap<String,Object>();
        ConsumableScriptBlocks.save(item,ConsumableScriptBlocks.starter(ConsumableScriptBlocks.ORE));
        ConsumableScriptBlocks.saveEditor(item,null,37);
        assertEquals("37",ConsumableScriptBlocks.duration(item.get("abilities")));
        var field = ConsumableScriptBlocks.editor(item.get("abilities"));
        assertTrue(field.value().contains("if-expression"));
        assertTrue(field.value().contains("gravel"));
    }

    @Test
    void interpretsTimerTargetsMessagesAndMiningWithoutAnEffectPreset() {
        var calls = new ArrayList<String>();
        var scheduled = new LinkedHashMap<String, List<RuleBlock>>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> nodes) {
                calls.add("timer:" + seconds + ":" + every);
                scheduled.put("timer", nodes);
            }
            public void mining(String owner, int seconds, List<RuleBlock> nodes) {
                calls.add("mine:" + seconds);
                scheduled.put("mine", nodes);
            }
            public Iterable<String> nearby(String owner, int radius) { assertEquals(7, radius); return List.of("injured", "healthy"); }
            public boolean hurt(String player) { return player.equals("injured"); }
            public void heal(String player, int hearts) { calls.add(player+":"+hearts); }
            public void message(String player, String message) { calls.add(player+":"+message); }
        });
        Object raw = List.of(
            Map.of("type","say","message","Go"),
            Map.of("type","repeat","seconds",12,"every",2,"children", List.of(
                Map.of("type","for-each-nearby-player","radius",7,"children", List.of(
                    Map.of("type","if-player-hurt","children", List.of(Map.of("type","heal","hearts",3))))))),
            Map.of("type","on-mine","seconds",21,"children",List.of(
                Map.of("type","if-ore","children",List.of(Map.of("type","multiply-drops","factor",3))))));
        engine.run(ConsumableScriptBlocks.validate(raw), "owner", "owner", false, value -> fail());
        assertEquals(List.of("owner:Go", "timer:12:2", "mine:21"), calls);
        engine.run(scheduled.get("timer"), "owner", "owner", false, value -> fail());
        assertEquals("injured:3", calls.getLast());
        engine.run(scheduled.get("mine"), "owner", "owner", false, value -> fail());
        engine.run(scheduled.get("mine"), "owner", "owner", true, value -> calls.add("x"+value));
        assertEquals(List.of("owner:Go", "timer:12:2", "mine:21", "injured:3", "x3"), calls);
    }
}
