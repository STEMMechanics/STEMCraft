/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package dev.stemcraft.api.service.rules;

import org.jetbrains.annotations.NotNull;

import java.util.Optional;

/** Registry for independently owned, declarative rule profiles. */
public interface RulesService {
    RulesService UNAVAILABLE = new RulesService() {
        @Override public Optional<RuleProfile<?, ?>> profile(String id) { return Optional.empty(); }
        @Override public boolean registerProfile(RuleProfile<?, ?> profile) { return false; }
        @Override public boolean unregisterProfile(RuleProfile<?, ?> profile) { return false; }
        @Override public Optional<ConsumableScripts> consumables() { return Optional.empty(); }
    };

    @NotNull Optional<RuleProfile<?, ?>> profile(@NotNull String id);
    /** Does not replace an existing profile with the same ID. */
    boolean registerProfile(@NotNull RuleProfile<?, ?> profile);
    /** Only the registered instance can be removed; built-in profiles are reserved. */
    boolean unregisterProfile(@NotNull RuleProfile<?, ?> profile);
    @NotNull Optional<ConsumableScripts> consumables();

    /** Addon block registration and dispatch; unavailable on older or disabled services. */
    default @NotNull ScriptBlocks scriptBlocks() { return ScriptBlocks.UNAVAILABLE; }
}
