# World journal

The world journal is separate from the existing World Record snapshots. Audit capture and guarded rollback are on by default in `survival` and `survival_*`. To set a different starting scope, configure `world-journal.worlds` (exact names or * patterns) and restart. Existing explicit `enabled: false` or `rollback-enabled: false` settings are respected. Existing data is not converted or deleted. Only operators or users granted `stemcraft.command.world.audit` can access it (along with the main world permission). Confirming a rollback and creating or releasing checkpoints also require `stemcraft.command.world.audit.rollback`. Changing recording and purging history require the separate `stemcraft.command.world.audit.manage` permission (operators by default).

- `/world audit inspect` shows recorded changes for the block you are looking at.
- `/world audit lookup world:survival player:Alex gamemode:survival since:7d` shows the most recent matches. Filters are optional; use a username or UUID and a UTC ISO timestamp or a relative `m`, `h` or `d` for `since:` or `until:`. Filter by `action:container-transfer` or `operation:<number>` for an exact grouped event.
- `/world record checkpoint <name> [world:<name>]` records a named position in the journal, `/world record checkpoints` lists them, and `/world record release <name>` stops a checkpoint retaining old rows.
- Entries older than four calendar months (UTC, configurable) are deleted in bounded batches. A checkpoint retains every complete operation in its world after that checkpoint until it is released. Retention is not a disk quota, and SQLite may reuse freed pages rather than immediately shrinking its file.

Observed events include block placement/break, block fire, fluid flow and level changes, sponge, pistons, growth/fade, explosions, buckets, and container click, drag, transfer and pickup. Hopper transfers between block inventories are recorded in one operation. The inspector identifies a player and game mode when Paper supplies a direct actor, not a guessed owner of fire or indirect events. A direct water bucket placement can now be followed through observed flow into empty blocks for two minutes; untracked, mixed, pre-existing and editor-created water stays unattributed. This correlation is in-memory and does not imply the whole resulting flood can be restored. These are observations, not a complete history: overlapping events in the same tick use the next captured state, and those edits are not treated as reversible, scripts and external editors can bypass Paper events, and there is no history from before capture started. Container records snapshot block inventories, not player inventories or dropped entities. No chest items appear in chat.

## Manage audit recording and history

- `/world audit status [world:<name>]` shows whether a world is recording, with a toggle for authorized in-game administrators. `/world audit enable [world:<name>]` and `disable` persist a per-world override. Disabling keeps existing history for lookup; after re-enabling, rollback cannot cross that gap. The global `enabled: false` setting turns the journal off entirely.
- `/world audit purge before:30d [world:<name>]` previews deleting entries strictly older than the cutoff. Use a duration such as `30d` or a full UTC timestamp. `/world audit purge all [world:<name>]` previews deleting all stored history for one loaded world. Neither command immediately deletes anything.
- `/world audit disable -d [world:<name>]` previews turning off recording and purging that world's history together. **Delete history** requires the preview's confirmation button or the exact `purge-confirm` command shown at the console. If the matched history or affected checkpoints change, review a new preview. Stop recording first with plain `disable` if a busy world keeps changing before you can confirm.
- Manual purge permanently removes the selected journal data and any checkpoint made incomplete by that deletion. It changes no world blocks and refuses if there is an unresolved rollback recovery entry.

## Limited rollback

Rollback commands preview first. For example, `/world audit rollback since:30m radius:10` selects changes within 10 blocks of where you stand. `radius:` is an optional in-game filter (1–128 blocks) for ordinary rollback, measured in all three dimensions from your starting block. The centre does not move at confirmation. If any part of an operation lies outside the sphere, that entire operation is skipped. Without `radius:`, the other filters apply to the selected world.

In-game audit results have **View** and, when supported, **Preview** links. **Confirm** only applies the specific preview the link came from; old links cannot confirm newer previews. The console uses the same typed commands without click links.

With `world-journal.rollback-enabled: true`, an authorised administrator can confirm their own preview in the same world within five minutes using `/world audit confirm world:survival`. The command refuses stale histories or changed blocks and will not run with legacy recording active. Batches are limited to 12 positions and only cover the current uninterrupted recording period.

- Block rollback covers isolated ordinary placements, Creative breaks and specific simple fire or water changes (for example, replacing a plain burned block or removing a remaining isolated fluid block). It will not replay physics, refill water, restore entities, or refund items. Survival breaks and blocks with special data stay read-only.
- Inventory rollback covers exactly one isolated transfer between two supported block containers, selected with `operation:<number>`. It checks both live snapshots, rejects open or changed containers, and requires one identical stack type to balance across both endpoints. It removes the items from the receiving side first, then restores the source. Player inventory edits, pickups, multi-inventory chains and same-tick collisions stay read-only.
- A checkpoint rewind refuses apply if any of its operations would be skipped. Bare World Record and legacy minigame rollback still use the original snapshot service.


The full list of expected and replacement states is committed to the journal database before touching the world. If anything interrupts the operation, the reference and unfinished states are kept in `world_journal_recovery` and `world_journal_recovery_cells`; further rollback against that world is blocked. Stop and inspect a backed-up copy of both the world and database before manual recovery. The system never auto-reapplies or clears an interrupted plan.


### Optional WorldEdit / FAWE observer

When `external-edits: true` (the default for an enabled journal), standard WorldEdit writes are captured through its edit-session extent. Compatible FAWE queues are observed by a read-only chunk post-processor using its old-state copy and committed block set, without Bukkit world lookups on worker threads. Each FAWE chunk is recorded as a group; it is not a server-wide atomic transaction for a whole edit session. A player is recorded only when the editing API supplies one. FAWE worker observations leave game mode unset rather than guess.

External captures record ordinary block states. Biome/entity writes, arbitrary tile NBT (including inventory edits done by an editor), edit paths that bypass the exposed hooks, and incompatible FAWE builds are unsupported. Known gaps or queue overflow produce a visible journal warning; external observations do not modify or cancel the underlying edit. Standard WorldEdit does not block rollback merely by being installed. For compatible FAWE versions, a before-write hook holds a permit until the same chunk's after-write hook records its result. Rollback doesn't start during a witnessed write, and a witnessed write waits briefly if a rollback is already applying in that world. There is no extra opt-in. Missing hooks, unmatched callbacks, pending work or known coverage gaps keep apply blocked instead of assuming the editor is idle. Edits that bypass the hooks, and FAWE edits themselves, are not made reversible by this interlock.

### Production validation gate

Do not enable journal rollback on a live server until a disposable copy with the exact Paper and plugin builds passes the relevant operations. For each case below, check both lookup attribution and the before/after world state; capture is not proof of safe restoration.

| Scenario | Verify |
| --- | --- |
| Doors and beds | Place, use, power, and break each half independently, including across a chunk edge. Both matching, loaded halves are captured for breaks; observed door interactions and power changes are logged. Apply is restricted to both matching, unoccupied halves of a recorded placement or Creative break. Check cancellation, support and recovery when one half changed. |
| Buckets and water | Source placement, flow, waterlogged stairs, removals, and blocks washed away. New water flow can inherit a directly observed bucket placer; pre-existing or mixed flow stays unattributed. Only isolated water placement and fluid states can be removed, without restoring a bucket. |
| Vines and pistons | Natural vine spread and same-cell face growth, plus sticky and ordinary pistons in all directions, including across a chunk border. A verified vine incident can be removed; piston moves are still audit-only. |
| Fire | Direct player ignition with flint and steel, spread and burned plain blocks. Verify refusal with mixed fire, unknown origin, special data, or unloaded surroundings. |
| Falling blocks | Same-entity takeoff and landing of gravel, sand and red sand. Verify that the landed copy is removed before the supported original is restored, and that drops, unloaded locations and unsupported restoration are refused. |
| Chest and hopper | Transfer named items, let other players change either container, and simulate interrupted apply. Both endpoints must balance; no duplicate items or overwrite on conflict. |
| WorldEdit and FAWE | Paste, set, undo, and large chunk writes on each installed version. Verify lookup results and coverage warnings. Test supported rollback with healthy WorldEdit present; for FAWE, test the before/after hook pair and confirm that a running edit delays rollback on the exact installed build. |

### Pistons

A piston stroke is journaled as one audit operation after its base, head, moved blocks' source and destination settle. The observer checks the expected destinations and does not record temporary moving-piston states. When Paper has already replaced the retracting base with a placeholder at event time, the journal checks its settlement but does not invent the old base state. An overlap, unloaded chunk, timeout or mismatch is flagged as a coverage gap; a mismatch observed after settling is labelled unverified. Piston strokes are not reversible through journal apply. Writing old block states back under a powered actuator can immediately replay the stroke or damage adjacent mechanics. An unsettled or incomplete piston capture also blocks applying a journal rollback in that world for this capture session.

### Roll back a verified bucket spill

Use an operation number marked `[water chain]` in the audit log with `/world audit water operation:<number> [world:<name>]`, then review and confirm it as usual. The preview includes the bucket source, observed spread and level changes linked to it, only when the entire affected area can be returned to its original dry state. It refuses mixed or pre-existing water, unattached damage, later edits, unloaded edges, past recording sessions and spills over 256 positions. It does not refill the bucket, restore washed-away blocks, or support lava. The same external editor safeguards apply.


### Roll back a verified vine, fire, or falling-block incident

Use an operation number from audit lookup. Preview first, then run `/world audit confirm world:<name>` within five minutes if apply is enabled.

- **Vines:** `/world audit vines operation:<number>` removes directly planted vanilla vines and the growth linked to them through Paper's vine events, including growth that adds extra faces to a tracked vine. It does not include glow berries, twisting or weeping vines. Untracked neighboring vines, later edits, and unloaded chunks cause refusal. Live proof is retained for up to 24 hours of one capture session.
- **Fire:** `/world audit fire operation:<number>` extinguishes fire linked to one direct player ignition with flint and steel and can restore plain burned blocks. It refuses mixed fire, missing history, unsupported direct burn damage or a hazardous/unloaded boundary, and cannot restore items, inventories, mobs, or unrecorded secondary physics damage. Live proof expires after 15 minutes or an interruption.
- **Falling blocks:** `/world audit falling operation:<number>` reverses one connected vanilla gravel, sand, or red sand fall where the same entity is observed leaving and landing. The landed copy is removed first; rollback requires stable solid support under the original and landing positions, a clear original position, and unchanged verified endpoints. It will not recreate a block that became an item or was otherwise lost. Restore missing support separately before retrying.

Vine and fire incidents are capped at 256 positions and must be handled together via their incident command, not cherry-picked with general rollback filters. Audit records survive a restart, but the live proof for applying these rollbacks does not. Checkpoint rewind still refuses to apply when it cannot undo the complete selection. Unresolved external edits or piston coverage still block applying changes; audit lookup remains available.
