# Survival chunk tracking and trim

Tracking is independent of World Changes rollback. By default the plugin records successful player placements, breaks, bucket fills/empties and item frame, painting and armour stand events in `survival` and `survival_*` worlds. The first strong edit marks a chunk. A weak edit, such as changing sign text, only refreshes an already marked chunk. Restart the plugin server after editing the YAML settings. The in-game per-world switches take effect immediately. Records contain a world UUID, chunk coordinates, the last edit time (UTC), and a manual Keep flag. They do not record player identities, walking or natural world changes. The recorder batches writes and flushes approximately every 30 seconds, on save, and on normal shutdown. A crash can lose the current batch.

```yaml
world-trim:
  enabled: false          # Leave off to collect data without allowing deletion.
  age-months: 12
  buffer-chunks: 3        # Three full rings of chunks, diagonals included.
  max-chunks: 64
  tracking:
    enabled: true
    worlds: [survival, 'survival_*']
    strong-edits: [place, break, bucket, furniture]
    weak-edits: [sign-text]
```

There is no backfill. A chunk without a record is never eligible. A record is not proof that a build is abandoned. Bulk WorldEdit/FAWE, direct plugin block writes, edits made while tracking was off and existing builds are not tracked by these listeners. Use manual Keep on known builds, spawn and areas edited that way. The age setting is a minimum, not a retention policy. Manual Keep never expires.

## Trim menu and tracking

- `/world trim` opens the menu for your current world; use `/world trim world:survival` to select another. Just opening it does not preview or trim anything.
- `/world trim enable` and `/world trim disable` set an exact-world tracking override. Use the menu's **Enable** or **Disable** button or add `world:<name>` to the command. All trim actions accept this selector; the console must specify it.

Overrides survive restarts. The global `world-trim.tracking.enabled: false` switch still turns off all tracking. Switching states does not erase existing edit records or Keep marks, load/unload worlds, or change the deletion setting. No edits are backfilled while tracking is off.

## Admin workflow

1. Use `/world trim keep [<chunk-x> <chunk-z>] [world:<name>]` to protect important areas, and `unkeep` only to remove an explicit Keep mark. If X/Z are omitted, use the chunk you are standing in; the console and cross-world commands need both. Coordinates are chunk coordinates. One marked chunk protects all configured neighbouring rings.
2. Before any deletion, take a separate full world backup or TrueNAS snapshot. Test recovery from a copy first. Set `world-trim.enabled` to true only for a planned maintenance window.
3. Run `/world trim preview [world:<name>]` and review the full coordinate list in the generated report. The preview leaves the world as it is. For a loaded world, it reads the saved region files without saving, moving players, or unloading anything. Only recorded chunks old enough **and** outside the protection buffer are considered. Each batch is limited to 24 region files and 256 MiB. If exceeded, reduce `max-chunks` and preview again. Unsupported, malformed and external chunk data are refused.
4. If the list is right, use **Confirm trim** or `/world trim confirm [world:<name>]` within five minutes, as the same admin. A Confirm button applies only its own preview. For a loaded world, the warning covers **all players present at confirmation**. The command moves them to the default world's spawn, asks Paper to save and unload the target, and only proceeds once the world is offline and its storage lock is available. It refuses the primary/default world, any world sharing storage with another loaded dimension, a failed player move or a refused unload. Players already moved stay in the default world.
5. The command checks the approved coordinates and stores again after saving and unloading. If they changed, run a new preview. For a world already offline at preview, any change to a target region file also invalidates the preview. It verifies copies of every affected terrain, entity and point-of-interest region file before replacing any region. Keep the backup and its `RESTORE.txt` until you've inspected the regenerated areas.
6. The command reloads a world it successfully unloaded after a successful trim, or after a refusal before replacement starts. A world already offline stays offline. A failure during replacement can leave the world offline for inspection; the command reports this and where to find the backup. Verify the surviving areas and turn deletion off again after maintenance.

A trim deliberately removes terrain and stored entities/POI in the selected chunks. A later visit generates new terrain using the server's current world generator. Do not restore edited region files while Paper is using them. If a trim or server stops partway, keep the world unloaded and use the generated recovery manifest or restore the full snapshot.
