package dev.stemcraft.service;

import java.util.Locale;

/** Derives IDs for newly named editor content, without normalizing existing IDs. */
final class EditorSlugs {
    private static final int MAX_LENGTH = 60;

    private EditorSlugs() {}

    static String itemId(String name) {
        String id = fromLabel(name);
        if (id.isBlank()) throw new IllegalArgumentException("Include at least one letter or number in the item name.");
        return id.substring(0, Math.min(id.length(), MAX_LENGTH)).replaceAll("-$", "");
    }

    static String packId(String name) {
        if (name.length() > MAX_LENGTH) throw new IllegalArgumentException("Keep the pack name to 60 characters or fewer.");
        String id = fromLabel(name);
        if (id.isBlank()) throw new IllegalArgumentException("Include at least one letter or number in the pack name.");
        return id;
    }

    private static String fromLabel(String name) {
        // Apostrophes belong inside a word; other punctuation still separates words.
        return name.toLowerCase(Locale.ROOT).replaceAll("['‘’]", "")
            .replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }
}
