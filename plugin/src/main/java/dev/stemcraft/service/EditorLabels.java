package dev.stemcraft.service;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/** Human labels for saved IDs. YAML values and navigation still use the original IDs. */
final class EditorLabels {
    private EditorLabels() {}

    static String title(String id) {
        String name = id.substring(id.lastIndexOf(':') + 1).replace('-', ' ').replace('_', ' ').trim();
        return Arrays.stream(name.split("\s+")).filter(word -> !word.isEmpty())
            .map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1).toLowerCase(Locale.ROOT))
            .collect(Collectors.joining(" "));
    }
}
