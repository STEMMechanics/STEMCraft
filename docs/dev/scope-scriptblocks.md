# World and server ScriptBlocks

Open **Create → World & server scripts** in the editor. On a public server, use an authenticated editor link. Create a **world script** to react in one selected world, or a **server script** to react across the server. The editor uses separate view and publish permissions: `stemcraft.scopescripts.edit` and `stemcraft.scopescripts.publish`. Both default to operators. Deactivating a pack stops its scripts without deleting them.

Example content in any pack YAML under `configs/`:

```yaml
server-scripts:
  welcome:
    name: Welcome players
    blocks:
    - type: scope-events
      children:
      - type: player-joined-server
        children:
        - type: say
          message: Welcome to STEMCraft!
world-scripts:
  survival-welcome:
    name: Survival guide
    world: minecraft:survival
    blocks:
    - type: scope-events
      children:
      - type: player-entered-world
        children:
        - type: say
          message: Find a safe place before nightfall.
```

Use the world selector to avoid guessing its stored name. World matching is exact: a world name or its Minecraft key, not a wildcard. A player entering their initial world is included. A same-world teleport is not another entry. **When a player leaves a world** also runs for a visit ending on disconnect. **When a player walks to another block** supplies the player and both block locations, and doesn't react to head turns or teleports. World scripts remember variables for each player separately between these player events, and discard that player's world-visit variables on exit. Do not use them as shared team or round scores.

A world script can also react **when the sun rises** (tick 0) or **when the sun sets** (tick 12000). These hats do not supply a player, and do not run on editor load, while the daylight clock is paused, or when a large time jump crosses the boundary. The same boundary isn't repeated when the clock moves backward and crosses it again while the world remains loaded.

Mob spawn, hurt, attack, and death can be used globally or in a selected world. These events supply a mob and a location, even if no player was involved. Hurt also gives you the attacker (when there is one), damage in hearts and cause. Attack gives you its target. Death gives you the pending drops, which can be changed before the items drop. There is no synthetic player or console command execution. The shared toolbox is the same one used by item scripts; some blocks need specific event chips. Scripts cannot recursively start another world/server script during the same event.

The web editor saves the definition to its existing YAML location; new definitions go into `configs/scope-scripts.yml`. Document revisions prevent overwriting a stale edit. A definition supports at most 24 blocks and eight event hats. At most 32 event scripts execute for any one signal as a safeguard against runaway event chains.

## Timing a route

Use **stopwatch seconds** as a number. Save it at the starting pad and
subtract that saved value from another reading at the finishing pad. Then
round or format the difference. This timer uses real elapsed time, so sleeping
in a bed and the Minecraft daylight clock do not affect it. Only subtract
readings taken during the same server run.

## Building with mobs

Drag the **Spawned mob** chip out of the spawn block. Each chip refers to its
own spawn, even when two mobs are spawned in the same event. The reference is
valid only in that event run. Use **mob exists?** to handle a failed spawn or
a mob that has died or become unavailable.

**Mobs within** searches a spherical range of up to 32 blocks and returns up to
24 loaded mobs, nearest first. Use the regular list loop and **mob in loop**
to work with each one. Locations without a world use the event actor's world;
a location from an entity or a world event already carries the world.

For example: spawn a zombie and a chicken at a location, check both chips with
**mob exists?**, equip the zombie's head slot with a **golden helmet**, then
put the chicken on the zombie. Hostile mob spawns respect Peaceful. Scripted
gear is not dropped as loot. Spawn attempts stay close to the event and cannot
load new chunks.

## Player Script

Open **Manage → Players**. The **Players** tab is a searchable list that opens
individual profiles. The **Player Script** tab edits one workspace for every
player, without opening a profile.

With `auth-type: none`, both tabs are available without sign-in, like the other
editor pages. With `code`, a valid local facilitator session can edit them.
Use `link` on public servers: the player who opens the link must be online and
have `stemcraft.playerscripts.manage` (operators have it by default). Preview
and console-issued links do not grant access.

Use the join, world-entry, world-exit or walking hat. Drag
the event’s **player** chip to use that player in your blocks. Entering the
first world on join counts; moving within the same world does not. Every
online player has separate variables, shared between their hats for that
session and discarded on disconnect. Saving edits changes the shared program;
it does not replay join events for players already online.

The workspace (including sticky notes) is stored in the server-local
`plugins/STEMCraft/player-scripts.yml` at `shared.blocks`, outside content
packs. Saves reject stale revisions. Legacy per-player workspaces remain in
the file unchanged but no longer run.

### Canvas layout and drafts

YAML scripts do not need canvas data. If no layout is saved, the editor lines
stacks up on the left. When saved from the editor, the optional `editor-layout`
keeps one `x`/`y` canvas position per event or My Blocks definition. Blocks
snapped below a stack follow its position; they have no coordinates of their
own. Disconnected stacks and empty event hats are saved under `drafts`; the
server does not execute them. For a native item `scriptblocks` list, the same
layout is stored beside the list as `scriptblocks-editor-layout`. Sticky-note
positions and sizes are still stored separately from block positions.

The item editor also keeps an unsaved draft in the current browser tab, so
refreshing can recover unfinished stacks and the canvas view. Local drafts
do not affect gameplay, and they do not follow the editor to other devices.
Saving updates the item without rebuilding its open workspace. If the
server's item changed, an older local draft remains viewable but cannot be
saved over the current item.

### Workshop signals and custom mob IDs

- **Play sound at** and **Show particles at** take a Location chip. They play only
  to players near that location, do not load chunks, and are rate-limited even
  if a script repeats them in a loop. Each menu contains a few brief effects
  that do not change the world.
- **Random whole number from … to …** includes both ends. Both inputs accept
  maths or variables, but must evaluate to whole numbers between −100,000 and
  100,000. For a one-in-four chance, compare a roll from 1 to 4 with 1.
- **Spawn custom mob** takes the same `pack/mob` ID shown in the custom mob
  editor's `/workshopmob` hint, and a Location. The pack must be enabled.
  Script spawns use the nearby/loaded-location and spawn-rate limits. The mob
  gets the pack's name, health and scripts, and its result chip can be used
  later in the same event. Check **Mob exists?** before using the chip.
- **Custom ID of** reads a mob chip. It returns its exact content-pack ID or
  empty text for an ordinary mob. To count your custom mobs nearby, set a
  counter to 0, loop over **Mobs within … blocks of …**, and increase the
  counter only when the loop's mob has the right custom ID. The nearby list is
  limited to the closest 24 mobs in loaded space, not a census of the world.

## Player progress, teams and workshop rounds

**Set my progress** and **Clear my progress** work on the player who triggered the
event, even inside a loop. Use the same namespaced key (for example
`museum:tour`) on the NPC and on the player or world scripts that continue the
story. **Progress … of …** reads it for that same event player and returns empty text
when it has not been set. These are short text values (up to 100 characters,
64 keys per player), saved with the player and not reset on world changes.
For progress that should reset on world exit, use a world script's visit
variables instead. World, server and Player Script also have a mob right-click hat, with a mob
chip for checking its custom name or custom mob ID. It doesn't duplicate the
Citizens NPC click hat. **Team name of** reads the player’s team from the server’s
main scoreboard. Players without a team return empty text; test this before
matching teammates.

A server administrator can set `entitlements.scriptblocks-badges` to a list of
permission-free badge IDs. The **Award player badge** block can award only those
IDs to the event player. It is idempotent and does not make permission-granting
badges available to scripts.

Use the **When a player places a block** hat with the block and location
chips for zone scoring, or **When a player right-clicks a block** to attach
a reset to a particular button location. Cancelled and simulated block
placements do not award points.

Give each simultaneous game a different namespaced round key, such as
`lab:race_a` and `lab:race_b`. Use **Open a round with my location as start**,
then **Join a round** in a participant’s script (one team ID per participant).
Use **round team … of …** to look up a participant’s team before checking
their wool colour and location; this does not overwrite the server’s
main scoreboard teams.
**Add a point to my score** uses the event player, not a player supplied by a
name, and only counts if they joined the round. **Show scores** tells only
participants still in the round’s world. The host must possess
`stemcraft.scriptblocks.round.host` and still own the round to show scores,
reset it or close it. **Reset scores and return players to start** leaves
membership in place, clears both personal and team totals, and moves only
online participants still in the same world to the known, clear starting
location. It does not edit any blocks. The same round key in another world is
a different round. Rounds are temporary, expire after four hours and do not
survive a server restart.

### Protected workshop fixtures

**Set block at [location] to [material]** places or replaces a normal Minecraft block within
eight blocks of an online player. It does not require Creative mode or a special
ScriptBlocks permission. It does not load chunks or drop the replaced block, and
cannot replace containers, other blocks with stored data, or unbreakable blocks.
Spawn and region protections still apply. Use **Location … blocks ahead of [player]**
plus **Offset** to build a short bridge in that player's facing direction.

**Flash lamp at** is a one-second, client-only flash: it does not power redstone
or mutate the underlying block and repeated calls do not stack. To make real
stage lamps stay lit, the server owner can opt in exact redstone lamp locations
in `config.yml` as entries of `scriptblocks.stage-lamps` (for example
`"workshop;120;64;205"`). Nothing is opted in by default. Use **Switch stage
lamp on** in that world's Sunset event and **Switch stage lamp off** at Sunrise.
The block must still be a loaded redstone lamp in the triggering world. Normal
redstone may change it later; leave script-controlled stage lamps disconnected
from redstone if the script should drive them exclusively.

### Mob firing and loaded updates

**When a mob shoots** is also available in server and world workspaces. It
supplies the mob, a projectile chip and the mob's firing location. It runs
when the shot is launched, even if the projectile misses.

For an attached **custom mob** use **When this mob shoots** and **Every second
while this mob is loaded**. The periodic hat only runs in a loaded chunk;
very large populations are processed in batches. Variables are separate for
each mob and shared across its hats. Numbers, text and booleans are saved
with that mob across chunk unloads and restarts. Lists and live object
references are not saved with the mob; get those again after a load.

### Drop an item at an offset

Make variables `dx`, `dz`, and `spot`. Set each horizontal offset to a random
integer from −4 to +4. If `dx × dx + dz × dz ≤ 16`, set `spot` to
**Offset [Location of player] X [dx] Y [4] Z [dz]**. If **Clear for a drop at
[spot]**, use **Drop item [cookie] at [spot] count [1]**. Store the location
once so the condition and drop use the same rolled spot. An obstructed or
unloaded position is skipped; the block checks again at the moment of the
drop. Normal item-spawn protections and Creative drop permissions still apply.
The action accepts vanilla and registered STEMCraft item IDs and is limited to four stacks per player
per two seconds, within eight blocks of the event player.
