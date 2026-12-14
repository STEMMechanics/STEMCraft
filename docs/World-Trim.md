# Survival chunk tracking and trim

Tracking is independent of World Changes rollback. By default the plugin records successful player placements, breaks, bucket fills/empties and item frame, painting and armour stand events in `survival` and `survival_*` worlds. The first strong edit marks a chunk. A weak edit, such as changing sign text, only refreshes an already marked chunk. Restart the plugin server after editing the YAML settings. The in-game per-world switches take effect immediately. Records contain a world UUID, chunk coordinates, separate last-modified and last-seen times (UTC), and a manual Keep flag. Successful player visits refresh Seen without marking Modified; tracked edits also refresh Seen. Stationary players are sampled at the flush interval. No player identities or natural world changes are recorded here. The recorder batches writes and flushes approximately every 30 seconds, on save, and on normal shutdown. A crash can lose the current batch.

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

Existing edit records also count as Seen; older visits cannot be backfilled. A missing record is not proof that terrain is unused, especially in worlds played before tracking was enabled. Bulk WorldEdit/FAWE, direct plugin block writes, edits made while tracking was off and existing builds are not tracked by these listeners. Use manual Keep on known builds, spawn and areas edited that way. Manual Keep never expires, and the retention timeframe does not purge tracking records.

## In-game tracking and preview

Run `/world trim` to open the current world's menu, with recording status, Enable/Disable, Modified and Seen counts, paginated lists and preview buttons. Seen includes Modified. Add `world:<name>` anywhere after `trim` to target another world. Console commands always require that selector.

- `/world trim enable` or `/world trim disable world:survival` sets a recording override for the selected world. Overrides survive restarts and preserve existing records. The global `world-trim.tracking.enabled: false` still disables all tracking.
- `/world trim list <modified|seen> [page] [world:<name>]` lists chunk coordinates and their most recent corresponding time.
- `/world trim preview modified 12mo world:survival` keeps chunks edited within that duration. Use `preview seen 90d` to also protect recently visited terrain. Valid examples are `12mo`, `90d` and `forever`; the configurable default is `world-trim.age-months`. With `forever`, all recorded activity of that type is retained.
- Both explicit modes preserve manual Keep marks and the buffer around retained chunks. They can include generated chunks without records. Review the unrecorded count and candidate coordinates: existing builds made before tracking, and changes it could not observe, may be lost. Use a clone first. Trim deletion defaults off.
- `/world trim preview` without a mode is a conservative preview of old recorded edits only. It does not include unrecorded chunks.
- Explicit previews scan at most 4,096 terrain region headers and select no more than one region's chunks at a time, subject to the chunk limit. Unsupported external chunk data and malformed files are refused. A two-second read/selection work budget protects the server on slow or large worlds; run previews during maintenance.

## Admin workflow

1. Use `/world trim keep [chunk-x chunk-z] [world:<name>]` to protect important areas. `unkeep` removes a manual Keep mark. Only players targeting their current world can omit both chunk coordinates; that uses the chunk underfoot. One marked chunk protects all configured neighbouring rings.
2. Before any deletion, take a separate full world backup or TrueNAS snapshot. Test recovery from a copy first. Set `world-trim.enabled` to true only for a planned maintenance window.
3. Open `/world trim [world:<name>]`, select a preview mode and review the full coordinate list in the generated report. The preview leaves the world as it is. For a loaded world, it reads the saved region files without saving, moving players, or unloading anything. Each batch is limited to 24 region files and 256 MiB. If exceeded, reduce `max-chunks` and preview again. Unsupported, malformed and external chunk data are refused.
4. If the list is right, use **Confirm trim** or `/world trim confirm [world:<name>]` within five minutes, as the same admin. A chat confirmation button only confirms the preview it belongs to; an older button cannot confirm a replacement preview. For a loaded world, the warning covers **all players present at confirmation**. The command moves them to the default world's spawn, asks Paper to save and unload the target, and only proceeds once the world is offline and its storage lock is available. It refuses the primary/default world, any world sharing storage with another loaded dimension, a failed player move or a refused unload. Players already moved stay in the default world.
5. The command checks the approved coordinates and stores again after saving and unloading. If they changed, run a new preview. For a world already offline at preview, any change to a target region file also invalidates the preview. It verifies copies of every affected terrain, entity and point-of-interest region file before replacing any region. Keep the backup and its `RESTORE.txt` until you've inspected the regenerated areas.
6. The command reloads a world it successfully unloaded after a successful trim, or after a refusal before replacement starts. A world already offline stays offline. A failure during replacement can leave the world offline for inspection; the command reports this and where to find the backup. Verify the surviving areas and turn deletion off again after maintenance.

A trim deliberately removes terrain and stored entities/POI in the selected chunks. A later visit generates new terrain using the server's current world generator. Do not restore edited region files while Paper is using them. If a trim or server stops partway, keep the world unloaded and use the generated recovery manifest or restore the full snapshot.
