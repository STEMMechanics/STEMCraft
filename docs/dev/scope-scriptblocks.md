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

Use the world selector to avoid guessing its stored name. World matching is exact: a world name or its Minecraft key, not a wildcard. A player entering their initial world is included. A same-world teleport is not another entry.

Mob spawn, hurt, attack, and death can be used globally or in a selected world. These events supply a mob and a location, even if no player was involved. Hurt also gives you the attacker (when there is one), damage in hearts and cause. Attack gives you its target. Death gives you the pending drops, which can be changed before the items drop. There is no synthetic player or console command execution. The shared toolbox is the same one used by item scripts; some blocks need specific event chips. Scripts cannot recursively start another world/server script during the same event.

The web editor saves the definition to its existing YAML location; new definitions go into `configs/scope-scripts.yml`. Document revisions prevent overwriting a stale edit. A definition supports at most 24 blocks and eight event hats. At most 32 event scripts execute for any one signal as a safeguard against runaway event chains.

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

## Individual player scripts

Open **Manage → Players**, choose an online or previously seen player, and open
**Scripts**. With `auth-type: none`, Players is available without sign-in, like the
other editor pages. With `code`, a valid local facilitator session can edit it.
Use `link` on public servers: the player who opens the link must be online and
have `stemcraft.playerscripts.manage` (operators have it by default). Reissue an
older link with `/editor` if it doesn’t include the permission. Read-only preview
and links issued from the console do not grant Players access.

Use **When (player) joins the server** or **When (player) enters a world**. Drag
the event’s **player** chip to use that player in the shared blocks. Entering
the first world on join counts; teleporting within the same world does not.
Personal scripts run after the world/server scripts from the same event and
only for the UUID on the selected profile. A change of username does not affect
the link. No player, inventory or game-mode changes are needed to attach it.

All hats for that player share one workspace. Its saved blocks (including sticky
notes) live in the server-local `plugins/STEMCraft/player-scripts.yml`, outside
content packs. Exporting a pack does not export player attachments. Saves
reject stale document revisions.
