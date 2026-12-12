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

import dev.stemcraft.api.service.editor.WebViewField;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * One rule domain: the saved editor data, source that it can compile, and event
 * context on which its programs run. A profile can supply different events
 * and actions without making unrelated hooks available to its editor.
 */
public interface RuleProfile<S, E> {
    @NotNull String id();
    @NotNull WebViewField editor(@Nullable Object saved);
    @NotNull Program<E> compile(@NotNull S source);

    @FunctionalInterface
    interface Program<E> {
        /** Run a validated program for this event, on the server thread. */
        void run(@NotNull E event);
    }
}
