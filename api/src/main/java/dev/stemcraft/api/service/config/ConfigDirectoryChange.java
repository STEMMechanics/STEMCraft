package dev.stemcraft.api.service.config;

import java.nio.file.Path;
import java.util.Set;

/** File layout/content changes detected in a registered YAML directory. */
public record ConfigDirectoryChange(Path directory, Set<Path> added, Set<Path> modified, Set<Path> removed) {
    public ConfigDirectoryChange {
        added = Set.copyOf(added);
        modified = Set.copyOf(modified);
        removed = Set.copyOf(removed);
    }
}
