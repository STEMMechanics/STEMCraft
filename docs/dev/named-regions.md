# Named Regions

`NamedRegions` permanently names biome territories and generated structures as chunks are discovered. It is a built-in feature, not a public `STEMCraftAPI` service; integrations should currently treat its SQLite schema and internal area model as implementation details.

## Discovery model

The feature runs only in worlds listed under `named-regions.worlds`.

Biome territories are sampled on a four-by-four-block grid. Orthogonally adjacent cells in the same biome family join the same region. If a newly sampled cell connects multiple regions, unlocked regions are merged; a locked, administratively renamed region takes precedence. The implementation groups Minecraft biomes into the configured families such as `plains`, `forest`, `ocean`, `mountains`, and `snow`. Minecraft 26.3's `dappled_forest` automatically belongs to the existing `forest` family and uses its name sources, forms, and map style; it needs no extra configuration.

Generated structures are stored separately using their structure bounding box. Structure variants are grouped into common families where appropriate, for example all village variants use `village` and all ruined portal variants use `ruined-portal`. Buried treasure and nether fossils are disabled by default because they are small and easily discovered; other structure families default to enabled unless explicitly disabled.

Biome regions are discovered when chunks load. Structures are added when their generated chunk is inspected, but remain hidden from the map until a player enters their bounding box. Entering a different named area can display its name and adds it to the coordinate bar.

## Naming

Names are unique across all active biome regions and structures, case-insensitively. A region ID deterministically selects a starting point in its pool, while unavailable candidates are skipped.

Configuration offers two naming approaches:

- `names.pools.<type>` supplies a complete, explicit pool and takes precedence for that type.
- `names.sources.<type>` and `names.forms.<type>` generate a larger pool. One-word sources are used directly and expanded through forms containing `{root}`; multi-word sources are treated as complete names.
- `names.additional-sources.<type>` adds themed roots to those sources without replacing existing lists. The bundled additions produce at least **800 new, distinct candidates per type**, after case-insensitive duplicate removal and the word limits. All twelve biome families and the four dedicated structure families have additions; other structure types use `additional-sources.default`. Set a type's additional list to `[]` to opt it out.

If a type has no source or form list, the corresponding `default` list is used. Generated candidates are compacted to at most two words for biome regions and three words for structures. Three-word structure names are also preserved when migrating older saved names. When every pooled candidate is unavailable, the feature creates a stable fallback from the friendly type and a letter code derived from the region ID.

When a region is merged or renamed, its former name is retired for `names.retirement-days`. Retired names cannot be reassigned until that period expires or an administrator releases them. Changing naming configuration affects only new names; use the regeneration command to update existing areas.

Missing `names.sources`, `names.forms` or `names.additional-sources` sections are restored from the bundled defaults during feature startup. The additional section upgrades existing servers without replacing their custom source, form or explicit pool lists. Additions stay under the live feature section, including legacy `named_regions` and `features.*` paths. Existing additional sections, including empty per-type opt-outs, are retained.

After installing the update, restart to install the missing additions. Saved region names remain unchanged. Run `/area regenerate *` to retry all fallback names with the expanded pools, or `/area regenerate <id>` for one region. A remaining fallback means the available names are still active or retired; `/area retired` lists reservations and `/area release *` makes retired names reusable while keeping active names reserved.

The capacity tests compare expanded pools against the same configuration without `additional-sources`, and require at least 800 new candidates for every family and the default structural fallback. They also cover assignment after the old Forest/Plains pools are fully reserved, custom forms, per-type opt-outs and persistence of the startup upgrade. See the [printable server checklist](named-region-name-expansion-test-checklist.txt).

## Player presentation

`display.title` and `display.subtitle` accept MiniMessage plus these placeholders:

| Placeholder | Value |
| --- | --- |
| `{name}` | Assigned area name |
| `{type}` | Friendly biome or structure family |

Either title line may be blank. Fade and display durations are configured in milliseconds.

When `coordbar.enabled` is true, the feature registers a `WORLD` coordinate-bar amendment named `named-region` at priority 50. Its `coordbar.format` supports `{name}` and `{type}`. The format must include any desired leading or trailing spacing because the coordinate-bar service does not add a separator.

## Pl3xMap integration

If Pl3xMap is installed and `map.enabled` is true, two live layers are registered:

- biome regions are polygons built from the actual discovered cell boundaries
- discovered structures are icons placed at the centre of their bounding box

The biome colour palette accepts `#RRGGBB` or `#AARRGGBB`. Each region deterministically selects a palette entry; its border uses the same RGB at full opacity. An empty palette falls back to the legacy `stroke-colour` and `fill-colour` settings. Ordinary map snapshots are rebuilt only when dirty and no more frequently than `map.update-minutes`. Explicit rename and name-regeneration commands rebuild the affected map snapshot promptly. Pl3xMap polls structure labels at least once per minute; viewport-tile overlays check for a new snapshot every 30 seconds.

The optional backfill scans existing Anvil region-file headers and gradually inspects already generated chunks without generating new terrain. By default it pauses while players are online. `map.backfill-period-ticks`, `map.backfill-max-in-flight`, and `map.backfill-only-when-empty` control the load it creates.

## Administration

The command root is `/area`, with `/namedregion` retained as a compatibility alias. It requires `stemcraft.command.namedregion` (or the specific read, teleport, and admin permissions below).

| Command | Purpose |
| --- | --- |
| `/area info [id|~]` | Describe an area by ID or the area containing the player |
| `/area list` | List active areas, up to 50 entries |
| `/area find <name>` | Search active and retired names |
| `/area nearby` | List the ten nearest areas in the player's world |
| `/area teleport <id>` | Teleport to the centre of an area |
| `/area rename <id|~> [name]` | Assign and lock a custom name, or choose a new generated name when omitted; `~` targets the named region containing you |
| `/area retired [type]` | Show currently quarantined names, optionally filtered by family |
| `/area fallbacks [type]` | Find areas using generated fallback names |
| `/area release <name|*>` | Make one or all retired names immediately available |
| `/area regenerate <id|*>` | Regenerate one name, or start a batched job to replace every fallback name for which a pooled name is available |

Use the UUID component or unique current-name slug printed by `info`, `list`, `find`, or `nearby` for commands that take `<id>`. For example, `area:<uuid>` or `area:elven-forest` targets an automatic area in `/region flag`, while `/area rename <uuid|slug>` accepts either ID directly. UUID-backed IDs remain canonical in storage for existing map and biome-cell references; slugs are additional lookup keys. Renaming updates the slug. Renaming always locks the area. Regenerating preserves its current lock state.

`/area info` opens a chat menu with region details and clickable rename, generated-name, and teleport actions when your permissions allow them.

Bulk regeneration processes a small number of regions per server tick to avoid blocking the watchdog. It reports progress every 250 regions, including the number processed, successfully regenerated, and still using fallbacks. Only one bulk regeneration job can run at a time.

## Persistence and lifecycle

Runtime state is stored in SQLite:

- `named_areas` holds names, kinds, types, bounds, discovery state, and the rename lock
- `named_region_chunks` stores the sixteen sampled cells in each chunk as integer region IDs in one row
- `named_region_worlds` and `named_region_ids` map compact integers to world names and public region IDs
- `named_region_merges` resolves merged regions without rewriting every affected cell
- `named_region_name_history` records retired names, their release time, and the reason for retirement

The feature owns migrations for these tables through the database service. Do not edit the tables while the plugin is running: in-memory indexes are authoritative until shutdown, and map data is cached between refreshes.

Schema v6 converts `named_region_cells` transactionally, preserving the 4×4-block sample resolution, then drops the legacy table and its index. Negative coordinates and separate worlds retain their original cell assignments. Both the compact rows and the schema version must commit before the migration is considered complete.

Deleting the legacy table frees SQLite pages for reuse; it does not immediately shrink the database file. Built-in database compaction checks for free pages on startup, before services and features use the connection. Because the region migration runs after that check, its freed space is reclaimed on the **following restart**. A feature reload does not vacuum the live database.

Configuration in `config.yml`:

```yaml
database:
  compact-on-startup: true
  compact-minimum-free-mib: 64
  compact-minimum-free-percent: 20
```

Both thresholds must be met. The startup check checkpoints the WAL, runs `VACUUM`, then checkpoints and truncates the WAL again. Logs report the before/after logical database sizes. Large databases can take time to compact and [SQLite may require up to twice the original database size in free disk space](https://www.sqlite.org/lang_vacuum.html). Insufficient space, a busy database, or a maintenance error defers compaction; normal database startup continues. Once compaction succeeds, it is skipped on later startups until enough unused pages accumulate again. This compacts the entire `database.db`, preserving active rows; it does not prune name history.

The feature is discovered through `BaseFeature`. Disabling it unregisters its coordinate-bar amendment and Pl3xMap layers, cancels backfill, and clears its runtime indexes; persisted area and history data remain available for the next enable.

To make all retired names immediately reusable, run `/area release *`. This clears the retirement cooldown while retaining name history; active names remain reserved. After updating the plugin, run `/area regenerate *` to replace existing fallback names using the current pools. This applies to all region types and does not restore old names to their former regions.
