# Survival chunk tracking and trim

Tracking is independent of World Changes rollback. By default the plugin records successful player placements, breaks, bucket fills/empties and item frame, painting and armour stand events in `survival` and `survival_*` worlds. The first strong edit marks a chunk. A weak edit, such as changing sign text, only refreshes an already marked chunk. Restart the plugin server after changing the tracking settings. Records contain a world UUID, chunk coordinates, the last edit time (UTC), and a manual Keep flag. They do not record player identities, walking or natural world changes. The recorder batches writes and flushes approximately every 30 seconds, on save, and on normal shutdown. A crash can lose the current batch.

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

## Admin workflow

1. Use `/world trim <world> keep <chunk-x> <chunk-z>` to protect important areas, and `unkeep` only to remove an explicit Keep mark. Coordinates are chunk coordinates. One marked chunk protects all configured neighbouring rings.
2. Before any deletion, take a separate full world backup or TrueNAS snapshot. Test recovery from a copy first. Set `world-trim.enabled` to true only for a planned maintenance window.
3. Safely unload the target world. The command does not unload it for you. If Paper still holds the storage lock (including another dimension sharing it), the command refuses to edit. A server that cannot unload the target should not use this live-server command to trim it.
4. Run `/world trim <world>` and review the full coordinate list in the generated preview file. Only recorded chunks old enough **and** outside the buffer of recent or manually protected chunks are considered. The command is intentionally limited to 24 region files and 256 MiB per batch. If exceeded, reduce `max-chunks` and preview again. It refuses unsupported, malformed or external chunk data rather than guessing.
5. If the list is right, use the **Confirm trim** action or `/world trim <world> confirm` within five minutes, as the same admin. A changed candidate list, setting or region file requires a fresh preview. There is no automatic trim. The command verifies copies of every affected terrain, entity and point-of-interest region file before replacing any region. Keep the backup and its `RESTORE.txt` until you've inspected the regenerated areas.
6. Load the world explicitly and verify the survivors. Turn deletion off again after maintenance.

A trim deliberately removes terrain and stored entities/POI in the selected chunks. A later visit generates new terrain using the server's current world generator. Do not restore edited region files while Paper is using them. If a trim or server stops partway, keep the world unloaded and use the generated recovery manifest or restore the full snapshot.
