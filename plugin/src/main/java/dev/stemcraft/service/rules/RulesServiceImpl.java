package dev.stemcraft.service.rules;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.rules.ConsumableScripts;
import dev.stemcraft.api.service.rules.RuleProfile;
import dev.stemcraft.api.service.rules.RulesService;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.service.BaseService;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Core registry and lifecycle for rules, independent of the item editor or ability service. */
public final class RulesServiceImpl extends BaseService implements RulesService {
    private final Map<String, RuleProfile<?, ?>> profiles = new ConcurrentHashMap<>();
    private static final String LEGACY_PROFILE_ID = "potions";
    private final ConsumableScriptProfile consumables;
    private final ScriptBlocksRegistry scriptBlocks;

    public RulesServiceImpl(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "rules");
        consumables = new ConsumableScriptProfile(api);
        scriptBlocks = new ScriptBlocksRegistry(consumables);
        profiles.put(consumables.id(), consumables);
    }

    @Override public void onEnable() {
        new ScriptGameActions(plugin).register(scriptBlocks);
        consumables.enable();
    }

    @Override public void onDisable() {
        consumables.disable();
        ScriptGameActions.clearRounds();
        profiles.clear();
        scriptBlocks.clear();
    }

    @Override public @NotNull Optional<RuleProfile<?, ?>> profile(String id) {
        return Optional.ofNullable(profiles.get(LEGACY_PROFILE_ID.equals(id) ? ConsumableScripts.ID : Objects.requireNonNull(id)));
    }

    @Override public boolean registerProfile(RuleProfile<?, ?> profile) {
        Objects.requireNonNull(profile);
        String id = profile.id();
        if (id == null || !id.matches("[a-z][a-z0-9-]{0,39}"))
            throw new IllegalArgumentException("Rule profile IDs use lowercase letters, digits and hyphens.");
        return !reserved(id) && profiles.putIfAbsent(id, profile) == null;
    }

    @Override public boolean unregisterProfile(RuleProfile<?, ?> profile) {
        Objects.requireNonNull(profile);
        String id = profile.id();
        if (reserved(id)) return false;
        var removed = new java.util.concurrent.atomic.AtomicBoolean();
        profiles.computeIfPresent(id, (key, current) -> {
            if (current != profile) return current;
            removed.set(true);
            return null;
        });
        return removed.get();
    }

    private static boolean reserved(String id) {
        return ConsumableScripts.ID.equals(id) || LEGACY_PROFILE_ID.equals(id);
    }

    @Override public @NotNull Optional<ConsumableScripts> consumables() {
        return profiles.containsKey(ConsumableScripts.ID) ? Optional.of(consumables) : Optional.empty();
    }
    @Override public @NotNull ScriptBlocks scriptBlocks() {
        return scriptBlocks;
    }
}
