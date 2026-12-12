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
