package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.stemcraft.service.rules.AttachedScripts.Hat.*;
import static dev.stemcraft.service.rules.AttachedScripts.Profile.*;
import static org.junit.jupiter.api.Assertions.*;

class GearChallengeExamplesTest {
    private final List<String> calls = new ArrayList<>();
    private final ConsumableScriptInterpreter<String> interpreter = new ConsumableScriptInterpreter<>(
        new ConsumableScriptInterpreter.Host<>() {
            public RulePositions.Point position(String target) { return new RulePositions.Point(0,64,0); }
            public void giveEffect(String target,String effect,int level,int seconds) {
                calls.add(target+":"+effect+":"+level+":"+seconds);
            }
            public Iterable<String> playersNear(String owner,String target,Map<?,?> query) {
                assertEquals("wearer",owner);
                assertEquals(5,query.get("radius"));
                assertEquals(true,query.get("exclude-owner"));
                return List.of("friend");
            }
            public void heal(String player,int hearts) { fail("Must preserve fractional hearts."); }
            public void healExact(String player,double hearts) { calls.add(player+":"+hearts); }
            public boolean hurt(String player) { return true; }
            public Iterable<String> nearby(String owner,int radius) { return fail(); }
            public void mining(String owner,int seconds,List<RuleBlock> blocks) { fail(); }
            public void timer(String owner,int seconds,int every,List<RuleBlock> blocks) { fail(); }
            public void message(String player,String message) { fail(message); }
        });

    private static AttachedScripts.Program example(String item,AttachedScripts.Profile profile) {
        var file = Path.of("..","docs","examples","workshop-rule-lab","configs","custom-items.yml").toFile();
        assertTrue(file.isFile());
        var conf = YamlConfiguration.loadConfiguration(file);
        var section = conf.getConfigurationSection("custom-items."+item+".abilities");
        assertNotNull(section);
        return AttachedScripts.compile(AttachedScripts.gearBlocks(section.getValues(false),profile),profile);
    }

    @Test void wornHatUsesExistingEffectAndExistingPlayerListLoop() {
        var helmet=example("lab-diving-helmet",ARMOUR);
        var boots=example("lab-healing-boots",ARMOUR);
        interpreter.runEvent(helmet.hats().get(ARMOUR_WORN),"wearer",Map.of());
        interpreter.runEvent(boots.hats().get(ARMOUR_WORN),"wearer",Map.of());
        assertEquals(List.of("wearer:water_breathing:1:2","friend:0.5"),calls);
    }

    @Test void genericDamageCauseCheckCancelsFallOnly() {
        var boots=example("lab-soft-landing-boots",ARMOUR);
        for (String cause : List.of("fall","fire","fall")) {
            var damage=new ConsumableScriptInterpreter.Damage("environment",null,2,()->calls.add(cause),n -> fail(),cause);
            interpreter.runEvent(boots.hats().get(ARMOUR_HURT),"wearer",
                new ConsumableScriptInterpreter.EventValues<>(Map.of(),null,null,damage));
        }
        assertEquals(List.of("fall","fall"),calls);
    }

    @Test void genericHealTakesExactFractionalDamageAndIgnoresZero() {
        var sword=example("lab-lifesteal-sword",SWORD);
        for (double dealt : new double[]{0,1.75}) {
            var damage=new ConsumableScriptInterpreter.Damage("mob",2+"/target",dealt,()->fail(),n -> fail());
            interpreter.runEvent(sword.hats().get(SWORD_DAMAGED),"wielder","struck",
                new ConsumableScriptInterpreter.EventValues<>(Map.of(),null,null,damage));
        }
        assertEquals(List.of("wielder:1.75"),calls);
    }

    @Test void rejectsDamageDealtChipUnderTheWrongHat() {
        var wrong=new HashMap<>(Map.of("type","sword-hit","children",
            List.of(Map.of("type","heal","hearts",Map.of("reporter","applied-damage")))));
        assertThrows(IllegalArgumentException.class,()->AttachedScripts.compile(List.of(
            Map.of("type","attached-events","children",List.of(wrong))),SWORD));
    }
}
