package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.RuleProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RulesServiceImplTest {
    @Test
    void profilesHaveIndependentIdsAndCannotReplaceRegisteredOwners() {
        var rules = new RulesServiceImpl(null, null);
        var consumables = rules.consumables().orElseThrow();
        assertEquals("consumables", consumables.id());
        assertSame(consumables, rules.profile("consumables").orElseThrow());
        assertSame(consumables, rules.profile("potions").orElseThrow());
        var first = profile("minigame-test");
        var second = profile("minigame-test");
        assertTrue(rules.registerProfile(first));
        assertFalse(rules.registerProfile(second));
        assertFalse(rules.unregisterProfile(second));
        assertFalse(rules.registerProfile(profile("potions")));
        assertFalse(rules.registerProfile(profile("consumables")));
        assertFalse(rules.unregisterProfile(consumables));
        assertSame(first, rules.profile(first.id()).orElseThrow());
        var observed = new java.util.ArrayList<String>();
        first.compile("start").run(observed);
        assertEquals(java.util.List.of("start"), observed);
        assertTrue(rules.unregisterProfile(first));
        assertTrue(rules.profile(first.id()).isEmpty());
    }

    private static RuleProfile<String, java.util.List<String>> profile(String id) {
        return new RuleProfile<>() {
            public String id() { return id; }
            public WebViewField editor(Object saved) { return WebViewField.text("sample", "Example", "", false, null); }
            public Program<java.util.List<String>> compile(String source) { return event -> event.add(source); }
        };
    }
}
