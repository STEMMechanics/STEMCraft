# World journal

The world journal is separate from the existing World Record snapshots. Audit capture and guarded rollback are on by default in `survival` and `survival_*`. To set a different starting scope, configure `world-journal.worlds` (exact names or * patterns) and restart. Existing explicit `enabled: false` or `rollback-enabled: false` settings are respected. Existing data is not converted or deleted. Only operators or users granted `stemcraft.command.world.audit` can access it (along with the main world permission). Confirming a rollback and creating or releasing checkpoints also require `stemcraft.command.world.audit.rollback`. Changing recording, viewing rollback recovery evidence and purging history require the separate `stemcraft.command.world.audit.manage` permission (operators by default).

- `/world audit inspect` shows recorded changes for the block you are looking at.
- `/world audit lookup world:survival player:Alex gamemode:survival since:7d` shows the most recent matches. Filters are optional; use a username or UUID and a UTC ISO timestamp or a relative `m`, `h` or `d` for `since:` or `until:`. Filter by `action:container-transfer` or `operation:<number>` for an exact grouped event.
- `/world record checkpoint <name> [world:<name>]` records a named position in the journal, `/world record checkpoints` lists them, and `/world record release <name>` stops a checkpoint retaining old rows.
- Entries older than four calendar months (UTC, configurable) are deleted in bounded batches. A checkpoint retains every complete operation in its world after that checkpoint until it is released. Retention is not a disk quota, and SQLite may reuse freed pages rather than immediately shrinking its file.

Observed events include block placement/break, block fire, fluid flow and level changes, sponge, pistons, growth/fade, explosions, buckets, and container click, drag, transfer and pickup. Hopper transfers between block inventories are recorded in one operation. The inspector identifies a player and game mode when Paper supplies a direct actor, not a guessed owner of fire or indirect events. A direct water bucket placement can now be followed through observed flow into empty blocks for two minutes; untracked, mixed, pre-existing and editor-created water stays unattributed. This correlation is in-memory and does not imply the whole resulting flood can be restored. These are observations, not a complete history: overlapping events in the same tick use the next captured state, and those edits are not treated as reversible, scripts and external editors can bypass Paper events, and there is no history from before capture started. Container records snapshot block inventories, not player inventories or dropped entities. No chest items appear in chat.

Player chat, commands, joins, departures and kicks are handled by STEMCraft's separate audit service when enabled. The world journal does not need another copy to restore blocks.

## Manage audit recording and history

- `/world audit status [world:<name>]` shows whether a world is recording, with a toggle for authorized in-game administrators. `/world audit enable [world:<name>]` and `disable` persist a per-world override. Disabling keeps existing history for lookup; after re-enabling, rollback cannot cross that gap. The global `enabled: false` setting turns the journal off entirely.
- `/world audit purge before:30d [world:<name>]` previews deleting entries strictly older than the cutoff. Use a duration such as `30d` or a full UTC timestamp. `/world audit purge all [world:<name>]` previews deleting all stored history for one loaded world. Neither command immediately deletes anything.
- `/world audit disable -d [world:<name>]` previews turning off recording and purging that world's history together. **Delete history** requires the preview's confirmation button or the exact `purge-confirm` command shown at the console. If the matched history or affected checkpoints change, review a new preview. Stop recording first with plain `disable` if a busy world keeps changing before you can confirm.
- Manual purge permanently removes the selected journal data and any checkpoint made incomplete by that deletion. It changes no world blocks and refuses if there is an unresolved rollback recovery entry.

## Deliberate mob events

`/world audit entities [world:<name>] [type:cow] [player:<name>] [since:1h]` lists deliberate egg, dispenser, breeding and command spawns. It also lists deaths with a directly attributed player damage source, or deaths of a recently seen deliberate mob. A spawn reason is not a player identity, so the journal does not invent one. Rows are read-only and belong to the same retention policy as other audit history.

Use `/world audit entities type:item [world:<name>] [player:<name>]` to see verified pickups of tracked one-item Survival block drops. The receipt shows the player, item, source block coordinates, and whether exactly one item reached a player inventory slot. It is audit history only. Pickups with no exact original drop, an ambiguous inventory change, or an unobserved completion are not attributed, and the journal never takes an equivalent item from an inventory.

## Limited rollback

Rollback commands preview first. For example, `/world audit rollback since:30m radius:10` selects changes within 10 blocks of where you stand. `radius:` is an optional in-game filter (1–128 blocks) for ordinary rollback, measured in all three dimensions from your starting block. The centre does not move at confirmation. If any part of an operation lies outside the sphere, that entire operation is skipped. Without `radius:`, the other filters apply to the selected world.

In-game audit results have **View** and, when supported, **Preview** links. **Confirm** only applies the specific preview the link came from; old links cannot confirm newer previews. The console uses the same typed commands without click links.

With `world-journal.rollback-enabled: true`, an authorised administrator can confirm their own preview in the same world within five minutes using `/world audit confirm world:survival`. The command refuses stale histories or changed blocks and will not run with legacy recording active. A batch of ordinary building blocks can change up to 256 positions. Other general rollback batches still have a 12-position limit. The in-game preview shows the total and the first 12 positions. Use a smaller radius or a shorter timeframe for a closer look. The console lists every position.

### Rolling back yesterday’s damage

After a normal restart, use the usual command, for example `/world audit rollback player:Alex since:2d radius:20`. Start a fresh preview after each restart. Confirm only after checking the proposed changes. A saved checkpoint can also be used across a clean restart. A later edit to the same position protects it even if the block looks identical. Unrelated activity elsewhere does not count against the 500-row history check.

For Survival breaks after a restart, add `drops:keep` to repair the blocks while leaving all items alone. This can leave an extra copy of the materials. Proof of ownership for automatic drop removal expires on restart. Player transactions and mob rewards still need their own evidence.

The journal saves the recording boundary per world on a healthy shutdown. If recording was disabled, the journal did not shut down cleanly, or the records predate this feature, earlier entries remain available for lookup only. Narrow the selection to the period with continuous recording. An unfinished rollback still requires separate recovery review. Starting the server never replays edits.

### Supported changes

- Ordinary building blocks include wool, concrete, terracotta, stained glass, timber, tuff, copper, ores and dry slabs. The journal preserves log axes, glazed terracotta facing and top, bottom or double slab geometry. A single loose slab cannot prove a double slab was recovered.
- A block state alone cannot reconstruct a chest inventory, support a falling block or recalculate a connected shape. These need separate checks. A mixed blast with any unsupported member is skipped as a whole, including when a radius cuts through its footprint.
- Block rollback covers ordinary placements, Creative breaks and specific simple fire or water changes (for example, replacing a plain burned block or removing a remaining isolated fluid block). It will not replay physics, refill water, restore entities, or refund items. For Survival damage, choose how to handle the drops as described below.
- Inventory rollback covers exactly one isolated transfer between two supported block containers, selected with `operation:<number>`. It checks both live snapshots, rejects open or changed containers, and requires one identical stack type to balance across both endpoints. It removes the items from the receiving side first, then restores the source. Use `/world audit inventory operation:<number>` for one verified Survival shift-click between an online player and one ordinary single chest or barrel, or one exact number-key or offhand swap (one side may initially be empty). Both shift-click directions are supported, while both inventories are unchanged and the original player is in the same session with the container closed. A barrel must be unlocked, unnamed and free of loot tables and plugin data. The witness is limited to five minutes and is not retained across restart. One exact whole-stack chest withdrawal via an empty cursor is also supported if a normal player close places the whole stack into one empty or matching partially filled main slot. Split returns, intervening clicks, non-player closes, other cursor actions, ground pickups, offline players, multi-inventory chains and same-tick collisions remain unsupported.
- Use `/world audit undo operation:<number>` to preview reversing a completed plain-block rollback even after a clean restart. It still needs the normal confirmation and refuses if newer history affected any selected cell. Block-only repairs are undoable. Repairs that reclaim items, or involve inventories, fluids or tile metadata, cannot be undone with this command.
- A checkpoint rewind refuses apply if any of its operations would be skipped. Bare World Record and legacy minigame rollback still use the original snapshot service.


The full list of expected and replacement states is committed to the journal database before touching the world. If anything interrupts the operation, the reference and unfinished states are kept in `world_journal_recovery` and `world_journal_recovery_cells`; further rollback against that world is blocked. Use `/world audit recovery [world:<name>] [page]` to see the reference, drop count, and which loaded block states match before or after. That check does not verify separately saved item entities or block metadata. For a newly recorded plain-block-only intent, `/world audit recovery-preview` can review cancelling the unfinished attempt and restoring its original blocks. Both audit management and rollback permissions are required. The witness expires after 24 hours. Every block must be loaded, match its saved before or after state, and have no newer journal changes. The confirm command checks again, saves the world, then logs completion and releases the SQLite lock. It does not resume the original rollback. Unsupported or legacy intents, inventory, metadata and drop cases remain locked for manual inspection of a backed-up world and database. The system never auto-reapplies or clears an interrupted plan.


### Optional WorldEdit / FAWE observer

When `external-edits: true` (the default for an enabled journal), standard WorldEdit writes are captured through its edit-session extent. Compatible FAWE queues are observed by a read-only chunk post-processor using its old-state copy and committed block set, without Bukkit world lookups on worker threads. Each FAWE chunk is recorded as a group; it is not a server-wide atomic transaction for a whole edit session. A player is recorded only when the editing API supplies one. FAWE worker observations leave game mode unset rather than guess.

For ordinary WorldEdit or FAWE building changes, use the same rollback preview, confirmation and undo commands. Both block states must be supported building blocks or air. The journal checks the loaded block against the editor result before allowing rollback. Conflicting same-tick edits and unverified queue results stay read-only. A partial selection of a FAWE chunk operation is skipped.

For supported same-shape edits, the journal can restore sign text, banner patterns, empty pot decorations and the note-block sound on an ownerless head or skull. Changing the profile, block shape or unrecognised metadata can prevent rollback.

External captures record ordinary block states. Biome/entity writes, arbitrary tile NBT (including inventory edits done by an editor), edit paths that bypass the exposed hooks, and incompatible FAWE builds are unsupported. Known gaps or queue overflow produce a visible journal warning; external observations do not modify or cancel the underlying edit. Standard WorldEdit does not block rollback merely by being installed. For compatible FAWE versions, a before-write hook holds a permit until the same chunk's after-write hook records its result. Rollback doesn't start during a witnessed write, and a witnessed write waits briefly if a rollback is already applying in that world. There is no extra opt-in. Missing hooks, unmatched callbacks, pending work or known coverage gaps keep apply blocked instead of assuming the editor is idle. Edits that bypass the hooks are not made reversible by the interlock. A compatible FAWE paste can roll back a plain or supported styled literal sign with unchanged block shape when the original and submitted metadata are both captured and the actual sign is verified after the write. Interactive/dynamic or differently filtered text, arbitrary NBT and inventories are not supported.

### Production validation gate

Do not enable journal rollback on a live server until a disposable copy with the exact Paper and plugin builds passes the relevant operations. For each case below, check both lookup attribution and the before/after world state; capture is not proof of safe restoration.

| Scenario | Verify |
| --- | --- |
| Doors and beds | Place, use, power, and break each half independently, including across a chunk edge. Both matching, loaded halves are captured for breaks; observed door interactions and power changes are logged. Apply is restricted to both matching, unoccupied halves of a recorded placement or Creative break. Check cancellation, support and recovery when one half changed. |
| Buckets and water | Source placement, flow, waterlogged stairs, removals, and blocks washed away. New water flow can inherit a directly observed bucket placer; pre-existing or mixed flow stays unattributed. The water command can drain a verified isolated spill and restore a supported floor torch or simple flower when its original drop was either disabled or can be reclaimed intact, without restoring a bucket. |
| Vines and pistons | Natural vine spread and same-cell face growth, plus sticky and ordinary pistons in all directions, including across a chunk border. A verified vine incident can be removed; a verified ordinary push or one-block sticky pull can be reversed after de-powering. |
| Fire | Direct player ignition with flint and steel, spread and burned plain blocks. Verify refusal with mixed fire, unknown origin, special data, or unloaded surroundings. |
| Falling blocks | Same-entity takeoff and landing of gravel, sand and red sand. Verify that the landed copy is removed before the supported original is restored, and that drops, unloaded locations and unsupported restoration are refused. |
| Chest and hopper | Transfer named items, let other players change either container, and simulate interrupted apply. Both endpoints must balance; no duplicate items or overwrite on conflict. |
| WorldEdit and FAWE | Paste, set, undo, and large chunk writes on each installed version. Verify lookup results and coverage warnings. Test supported rollback with healthy WorldEdit present; for FAWE, test the before/after hook pair and confirm that a running edit delays rollback on the exact installed build. |

### Pistons

A piston stroke is journaled as one audit operation after its base, head, moved blocks' source and destination settle. The observer checks the expected destinations and does not record temporary moving-piston states. When Paper has already replaced the retracting base with a placeholder at event time, the journal checks its settlement but does not invent the old base state. An overlap, unloaded chunk, timeout or mismatch is flagged as a coverage gap; a mismatch observed after settling is labelled unverified. Use `/world audit piston operation:<number>` to preview a proved ordinary push (including lateral slime or honey payloads) or a verified sticky retraction (including a lateral slime payload). The actuator must be de-powered and retracted; rollback only restores the payload cells. Writing old block states back under a powered actuator can immediately replay the stroke or damage adjacent mechanics. An unsettled or incomplete piston capture also blocks applying a journal rollback in that world for this capture session.

### Roll back a verified bucket spill

Use an operation number marked `[water chain]` in the audit log with `/world audit water operation:<number> [world:<name>]`, then review and confirm it as usual. The preview includes the bucket source, observed spread and level changes linked to it, only when the entire affected area can be returned to its original dry state. It refuses mixed or pre-existing water, unattached damage, later edits, unloaded edges, past recording sessions and spills over 256 positions. It can restore a plain floor torch or supported single-block flower. Crops, special block data and multi-block plants stay unsupported. With block drops enabled, the original drop must still exist without merging, pickup or alteration, and the proof is valid for up to four minutes in the same recording session. It does not refill the bucket or support lava. The same external editor safeguards apply.


### Repair Survival and explosion damage

Start with `/world audit rollback player:Alex since:5m radius:12`. A selection made up entirely of recent, individually witnessed Survival breaks can restore up to 256 ordinary building blocks. The preview shows how many original loose drops will be reclaimed. Each break must have one distinct, unchanged drop and no XP. If a drop disappears or is replaced between preview and confirmation, the entire batch is refused. Drop evidence lasts up to 4,800 ticks.

For block repair alone, explicitly add `drops:keep`. Examples include `/world audit rollback player:Alex since:5m radius:12 drops:keep` and `/world audit rollback action:explosion since:5m radius:12 drops:keep`. Confirm only after reviewing the affected positions and skipped operations.

**Keeping drops can leave extra materials.** As in a CoreProtect block rollback, this restores ordinary blocks even when drops have been collected. It leaves ground items, XP, chest contents and player inventories alone. It cannot restore block entities, containers or unsupported shapes. An explosion is selected as a whole, so a radius that cuts through its footprint or an unsupported block can exclude the entire operation. Use `action:explosion-no-drops` for zero-yield explosions.

### Reclaim one original drop

Use `/world audit reclaim operation:<number>` on a recent verified plain-block break with a single ordinary item drop and no XP. The event must match the expected original material/drop pair and safe surroundings; its preview binds the exact Paper drop entity. Confirm reclaims only that entity and restores the original block. A picked-up, merged, unloaded, missing or changed drop, newer block activity or unsafe surroundings cause refusal. It does not refund tool durability or recreate a drop.

### Roll back one source in a confined pool

Use `/world audit basin operation:<number> [world:<name>]` with the bucket operation for the source to remove, or use **Basin** on that operation's audit page. Preview first, then confirm while the placements are recent (within two minutes of capture). It keeps the other recorded bucket sources and adjusts or dries only affected water cells.

This supports up to 32 cells in a flat enclosed pool with two to four recorded bucket sources, or a stepped channel with one top and one bottom source. Each upper run must be straight and have a single outlet. Up to four consecutive one-block falls are supported. The journal checks the floor, walls, roof, original dry cells and live water levels against the recorded sources. Open terrain, unrecorded or converted sources, washouts and waterlogged blocks are outside this basin command. Breaching a wall, water entering through the roof, or losing history invalidates the confirmation.

### Roll back a verified vine, fire, or falling-block incident

Use an operation number from audit lookup. Preview first, then run `/world audit confirm world:<name>` within five minutes if apply is enabled.

- **Vines:** `/world audit vines operation:<number>` removes directly planted vanilla vines and the growth linked to them through Paper's vine events, including growth that adds extra faces to a tracked vine. It does not include glow berries, twisting or weeping vines. Untracked neighboring vines, later edits, and unloaded chunks cause refusal. Live proof is retained for up to 24 hours of one capture session.
- **Fire:** `/world audit fire operation:<number>` extinguishes fire linked to one direct player ignition with flint and steel and can restore plain burned blocks. It refuses mixed fire, missing history, unsupported direct burn damage or a hazardous/unloaded boundary, and cannot restore items, inventories, mobs, or unrecorded secondary physics damage. Live proof expires after 15 minutes or an interruption.
- **Falling blocks:** `/world audit falling operation:<number>` reverses one connected vanilla gravel, sand, or red sand fall where the same entity is observed leaving and landing. The landed copy is removed first; rollback requires stable solid support under the original and landing positions, a clear original position, and unchanged verified endpoints. It will not recreate a block that became an item or was otherwise lost. Restore missing support separately before retrying.

Vine and fire incidents are capped at 256 positions and must be handled together via their incident command, not cherry-picked with general rollback filters. Audit records survive a restart, but the live proof for applying these rollbacks does not. Checkpoint rewind still refuses to apply when it cannot undo the complete selection. Unresolved external edits or piston coverage still block applying changes; audit lookup remains available.


### Recent mob deaths

Use `/world audit entities` to find a logged death. If **Restore** appears,
it opens a preview; the console equivalent is
`/world audit entity-revive operation:<id> world:<name>`. The command
requires audit management and rollback permissions. It can restore some
recent passive and hostile mobs while their original drops and experience are still
present and unchanged. If anyone collected the loot, it will not restore
the mob or remove items from any player's inventory.


When a mob restore was interrupted, use `/world audit recovery world:<name>`.
If it offers a preview, the journal has a receipt for a saved restore or a
cancelled spawn. Confirm to finish its audit record. This does not spawn a
mob, remove loot or change blocks. If the outcome cannot be proved, the
recovery record remains locked for inspection instead of replaying the restore.

The same recovery command can finish the audit of a saved Survival reclaim
after a failed audit write. It requires a saved receipt, an exact match for
every restored block and the absence of every recorded original item entity.
It never recreates or reclaims an item during recovery.

A verified transfer can include either one ordinary chest or a native
double chest shift-click. A double-chest preview includes both physical
halves and the player; a change to either half invalidates confirmation.

If both restored inventories were saved but the journal could not finish
the database update, `/world audit recovery-preview world:<name>` can finish
the record without moving any items. The player must be online, with menus
closed, and their inventory and all chest positions must match the saved
result. A rollback interrupted before a result was verified stays locked.

A recently killed, eligible tamed wolf or cat can be restored to its
original owner even when the killer was another player. The command
requires the original tame state and uncollected rewards to be verifiable;
custom data, armour or an owner change during spawn causes refusal.

Adult tamed horses, donkeys and mules must have an empty inventory, no riders and no active
interaction. Pack chests are excluded. The journal verifies the original owner, horse coat and markings where applicable,
domestication, jump strength, speed, health, age, name and AI. Saddled or
equipped mounts are excluded.

For a supported FAWE block entity, the recovery preview can also finish
the audit of a saved result after an interruption. It rechecks the exact
saved tile data before unlocking. It does not apply the block data again.

A verified saved piston, water or tracked spread rollback can offer the
same recovery preview. It confirms the exact loaded result and finishes
the database audit; it does not replay block physics or reclaim items
again. If a previous attempt did not reach a verified save, the lock
remains in place instead of guessing what happened.

For an ordinary chest-to-hopper pull, the journal records the original
physical source before the hopper temporarily presents the moving item in
its source slot. A conserved pair can be previewed and reversed. If its
result was saved but the audit write failed, a matching recovery receipt
finishes the audit without changing either inventory again.

On online-mode servers, a recent proved inventory transfer can survive a
normal disconnect and an authenticated rejoin within 60 seconds in the
same server process. Paper must load the one-use marker and the exact
inventory for the same account; all chest positions must still match.
Use a fresh preview after rejoining. Offline edits, restarts, transfers
between servers, and admissions without a verified profile are excluded.
