# Regions and areas

STEMCraft has two related command roots:

- <code>/region</code> (<code>/rg</code>) creates player-defined protections from WorldEdit selections and manages flags.
- <code>/area</code> (<code>/namedregion</code>) inspects and renames the automatically discovered biome territories and structures.

Flags set through <code>/region</code> can target either kind of shape. They apply to everyone inside the target; there are no region owners, members, or manager lists. Players need the relevant STEMCraft permission to create or administer definitions.

## Player-defined regions

| Command | Purpose |
| --- | --- |
| <code>/region</code> | Open the command menu with clickable links |
| <code>/region create &lt;id&gt;</code> | Save the current WorldEdit selection as a protected region |
| <code>/region update &lt;id&gt;</code> | Replace its bounds with your current WorldEdit selection |
| <code>/region info</code> | List every region and named area containing you, plus effective flags and their source |
| <code>/region info &lt;target&gt;</code> | Inspect one region or area, including bounds, priority, and clickable actions |
| <code>/region here [page]</code> | Browse regions, areas, and active flags at your location |
| <code>/region list [page]</code> | Browse saved regions |
| <code>/region select &lt;id&gt;</code> | Load the region bounds into your WorldEdit selection |
| <code>/region flag &lt;target&gt; &lt;flag&gt; &lt;value&gt;</code> | Set a protection or context flag |
| <code>/region flags [target] [page]</code> | Browse a target’s flags, with set flags first and edit links for admins |
| <code>/region priority &lt;id&gt; &lt;number&gt;</code> | Set overlap priority for a player-defined region |
| <code>/region remove &lt;id&gt;</code> | Delete a player-defined region |

Only canonical commands and flag names are suggested. Existing shortcuts and aliases still work. Region IDs are lowercase and must match <code>[a-z0-9][a-z0-9_.-]{0,39}</code>. They are unique across all worlds. Creating a region requires <code>stemcraft.region.create</code>; <code>stemcraft.region.admin</code> grants server-wide create, update, flag, priority, selection, and removal access. Console can administer regions.

New regions start with <code>build=deny</code>, which applies to everyone. Set <code>build allow</code> to open building and container access, or set more specific flags to control each action. There is no per-owner region quota; <code>regions.max-region-volume</code> limits the selection size for non-admin creators.

## Targets and precedence

A plain target names a player-defined region. Use <code>~</code> for the player-defined region at your current location. Automatic named areas use <code>area:&lt;uuid&gt;</code> or <code>area:&lt;slug&gt;</code>, for example <code>area:123e4567-e89b-12d3-a456-426614174000</code> or <code>area:elven-forest</code>. The slug comes from the current display name and is unique server-wide. <code>area:id:&lt;uuid&gt;</code> and <code>area:name:&lt;slug&gt;</code> make the lookup explicit. Use <code>area:&lt;type&gt;</code> or <code>area:type:&lt;type&gt;</code> to set a default for every automatically named area of that type, such as <code>area:mineshaft</code> or <code>area:plains</code>.

Automatic area database IDs remain UUID-backed so existing map and biome-cell references keep working. Slugs are additional unique lookup keys; UUID IDs are not migrated to slugs.

For a flag at one location, an explicit player-defined region takes precedence over automatic area flags. Among overlapping player-defined regions, higher priority wins; at equal priority, a deny wins. Within automatic areas, the specific area ID or slug overrides its type-wide flag. <code>/region priority</code> applies to player-defined regions.

Tab completion offers player-defined regions, the current location (`~`), and
named area targets where applicable. For `/region flag`, the final suggestions
depend on the selected flag. You can also enter an exact target that is not in
the suggestions.

## Flags

State flags accept <code>allow</code>, <code>deny</code>, or <code>unset</code> (<code>true</code>/<code>false</code> and <code>none</code> are accepted aliases).

| Flag | Effect when denied |
| --- | --- |
| <code>build</code> | Blocks breaking, placing, use, and container access |
| <code>block-break</code> | Blocks block breaking |
| <code>block-place</code> | Blocks block placement |
| <code>use</code> | Blocks block and entity interaction |
| <code>entity-use</code> | Blocks right-clicking entities inside the target |
| <code>chest-access</code> | Blocks access to shared containers, not the player’s personal inventory or Creative menu |
| <code>item-drop</code> | Blocks players dropping items |
| <code>item-pickup</code> | Blocks players picking up dropped items |
| <code>pvp</code> | Blocks player-versus-player damage |
| <code>damage-animals</code> | Blocks player damage to animals |
| <code>mob-spawning</code> | Blocks creature spawning unless the winning rule specifically allows that spawn reason |
| <code>natural-spawning</code> | Blocks spawns reported as natural or generated with a new chunk |
| <code>command-spawning</code> | Blocks command spawns such as vanilla <code>/summon</code> |
| <code>entry</code> | Blocks players entering the target |
| <code>fall-damage</code> | Blocks fall damage to players |
| <code>fire-spread</code> | Blocks fire spreading |
| <code>tnt</code> | Blocks primed TNT explosions |
| <code>creeper-explosion</code> | Blocks creeper explosions |
| <code>other-explosion</code> | Blocks other entity and block explosions |

<code>/region flag &lt;target&gt; game-mode &lt;survival|creative|adventure|spectator|unset&gt;</code> changes players' mode while they are in the target, then restores the mode they had before entering. The existing game-mode inventory feature switches to that mode's separate inventory profile.

<code>/region flag &lt;target&gt; weather-lock &lt;clear|rain|snow|unset&gt;</code> sets weather for each player in the target and restores their normal world weather after they leave. <code>snow</code> locks the local weather to downfall; Minecraft renders snowfall only in biomes where snow is supported. This does not change world weather or world mechanics.

<code>/region flag &lt;target&gt; time-lock &lt;day|noon|night|midnight|0–23999|unset&gt;</code> fixes the time only for players inside the target. This changes the appearance of the sky, not world time or mechanics. On exit, the player's previous clock setting is restored.

To stop natural spawns in a workshop region but still let players with existing summon permission use the command:

```text
/region flag workshop natural-spawning deny
/region flag workshop command-spawning allow
```

The more specific spawn reason takes precedence over <code>mob-spawning</code> within the same target. In overlaps, normal source and region priority still apply first. Other spawns (for example eggs, spawners and plugin API calls marked <code>CUSTOM</code>) continue using <code>mob-spawning</code>. These flags do not grant command permissions or bypass an existing world or plugin restriction.

To allow Creative participants to right-click villagers or NPCs without giving them a permission, use <code>/region flag workshop entity-use allow</code>. The player and entity must both be at locations where this flag resolves to <code>allow</code>. This lifts only STEMCraft's Creative entity-use restriction: region <code>use</code> rules, build restrictions, mode boundaries, and other plugins can still deny the click. It does not grant chest access, item drops, or any LuckPerms permission. Set it to <code>unset</code> to remove the local exception.

### Creative interaction API

Regions registers its exception through <code>api.protections()</code>, the same API available to minigames and other plugins. Register a namespaced predicate with <code>registerCreativeEntityInteractionExemption(key, (player, target) -&gt; ...)</code>. Evaluate your own game or location rules for each click and unregister the key when your feature disables. Returning <code>true</code> skips only the Creative entity-interaction restriction; it never uncancels an event or changes a player's permissions.

For a creative workshop, set <code>game-mode creative</code>, <code>item-drop deny</code>, <code>item-pickup deny</code>, and <code>chest-access deny</code>. Set <code>build allow</code> as needed for building activities. The separate game-mode inventory profile prevents creative inventory changes from becoming survival inventory changes.
