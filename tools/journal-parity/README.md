# Disposable world-journal comparison fixtures

These manual JavaPlugin sources reproduce reference cases described in
[the parity checklist](../../docs/World-Journal-Parity.md). They are excluded
from the plugin source sets and are not production plugins.

- Use Java 25 and Paper 26.3 build 273. Use CoreProtect CE 25.0 with its
  default logging and API enabled for reference runs.
- Each source is one fixture. Compile with Paper API and the relevant
  plugin/API classes, then package the compiled fixture class and a
  `plugin.yml` with `main` set to the source class, `version: 1` and
  `api-version: '26.3'`. CoreProtect fixtures also need
  `depend: [CoreProtect]` and CoreProtect's release jar present.
- The STEMCraft piston, flood and chest fixtures use isolated in-memory SQLite and supply
  the journal with the real Paper event/scheduler bridge from the test
  harness. Include STEMCraft API and journal classes, plus SQLite JDBC, in
  the fixture jar. Include the compiled WorldEdit journal bridge classes for
  loading the journal, but do not install WorldEdit unless the test requires it. It invokes the audit command dispatch and the actual
  rollback writer; it does not depend on CoreProtect.
- Start only on loopback, in a disposable world with no production data.
  Each fixture places blocks and may perform a real rollback in that world.
  Capture the fixture markers and final block states from the server log.
- The CoreProtect piston fixture can be repeated with
  `-Dstem.parity.keep-piston-powered=true`. The flood fixture constructs a
  bucket event for a test actor before running native water ticks; it is not
  a test of a real logged-in client or pickup attribution.

- The chest fixture intentionally sets the yield of its test blast to zero,
  checks that no chest shell dropped and verifies the original contents
  remain in the same dropped entity after restoring the empty shell. It
  does not test a normal-yield rollback or restore inventory contents.

- Run STEMCraft flood fixtures with `-Dstem.parity.flood-drops=true` for
  normal drops, add `-Dstem.parity.flood-lose-drop=true` to exercise refusal
  at confirmation, or use `-Dstem.parity.second-spill=separate` / `mixed`
  for independent or touching sources. The CoreProtect fixture reports
  before/after torch drop counts separately from its final block states.

- `FaweSignIntegration` requires FAWE 2.16.3 and declares
  `depend: [FastAsyncWorldEdit]`. It performs a real paste at nonzero
  chunk coordinates, checks that one reversible observation was emitted,
  and verifies exact restored supported metadata via the typed writer.

- `StemcraftUndoReference` seeds one exact placement audit row, verifies
  rollback and undo via the journal command handler, checks that newer
  history blocks replay, then verifies that recovery inspection leaves
  the prepared SQLite record and the real block unchanged.

- `FaweJournalCommandIntegration` tests the full FAWE → SQLite → journal
  command path on loopback, including the post-write cooling guard.
- `PlayerTransferLoopback` uses native inventories and a synthetic accepted
  shift-click (not a logged-in client). It exercises both transfer directions
  and refusal after a player slot changed and returned to the same value.
  Its compile classpath also needs the Paper server jar for the embedded fixture player.

- `CoreProtectLateralReference` and `StemcraftLateralReference` test a
  two-block slime payload, then honey with `-Dstem.parity.honey=true`.
  They check source and destination cells; the STEMCraft fixture first
  verifies refusal while powered.

- To compare a normal flower washout, add `-Dstem.parity.washed=POPPY`
  to each flood fixture. The fixture plants it on dirt and reports the
  original drop separately from the post-rollback block state.

- `StemcraftBasinReference` compares the two-source rollback with
  `-Dstem.parity.basin-mode=native-single` and also tests a wall breach
  with `-Dstem.parity.basin-mode=unsafe-boundary`. The matching
  `CoreProtectMixedBasinReference` records both source placements before
  the water meets and reports the exact remaining field after rollback.

- `StemcraftRestartRecoveryReference` uses one disposable world and
  file-backed SQLite across three separate Paper launches: set
  `-Dstem.parity.recovery-stage=prepare`, then `repair`, then `inspect`.
  The first stage saves only one intended block write to simulate a
  partial rollback. The last stage checks that world and audit state
  survive another restart. It does not simulate an OS crash.

- Add `-Dstem.parity.basin-branch=true` to the basin fixture for a
  compatible 12-cell branched pool. The remaining-source control checks
  both different water levels and the dry tip.
- `CoreProtectStickyLateralReference` and `StemcraftStickyLateralReference`
  compare a two-block lateral slime pull with an ordinary settled
  sticky piston after power is removed.

- `StemcraftThreeSourceReference` with `-Dstem.parity.basin-branch=true`
  removes one of three sources. Repeat with `-Dstem.parity.basin-mode=native-single`
  for the otherwise identical two-source control.
- `HotbarSwapLoopback` uses a real number-key packet object and native
  inventory screen handler with an embedded Paper player. It tests
  two occupied slots and audit-only offhand; it does not log in a client.
- `FaweJournalRichCommandIntegration` checks nested styled literal text
  through the full native FAWE and SQLite command path.

- `ExactSlotSwapLoopback` exercises five native packet cases covering
  occupied or empty hotbar and offhand exchanges, with exact retained
  item metadata and versioned player snapshot checks.
- `StemcraftMobAuditReference` checks Paper spawn and death events for
  one UUID, a natural-spawn decoy, and separate entity/block lookups.

- `StemcraftMobRemovalReference` previews and removes one fresh, unchanged
  cow after 40 ticks; repeat with `-Djournal.mob.pig=true` for a pig. Both
  require a new disposable world, and check that an identical nearby animal
  and a renamed target survive and that no drops were produced.

- `SurvivalDropLoopback` and `CoreProtectSurvivalDropReference` use the
  actual Paper Survival block-break path with an embedded player. The
  reference leaves the original cobblestone drop; STEMCraft reclaims it
  and refuses to restore the block if the item is gone at confirmation.

- `CursorCloseLoopback` exercises native left pickup and normal close,
  then checks exact named-stack restoration and rejects merged stacks,
  intervening clicks, and plugin-initiated close.

## Additional native cases after 925bc3a

Use fresh loopback copies for each independent case. Use the same files only
for the second start of a restart pair. The first start of those pairs halts
the disposable JVM with exit code 91. Keep server jars and saves outside the
repository. Paper internals in the embedded-player fixtures require the
patched 26.3-273 server jar and its libraries on the compiler classpath.

| Fixture | JVM properties and checks |
| --- | --- |
| `CoreProtectPlayerDeathReference`, `PlayerDeathLoopback` | Default compares all player slots and four original entities against an identical spare. Run the latter separately with `-Djournal.death.missing=true` and `-Djournal.death.keep=true`. Use `-Djournal.death.collected=true` for the native pickup, two merges and deposit into a chest followed by a refused return. |
| `PlayerDeathLoopback` | First use `-Djournal.death.interrupt=true`, then replace it with `-Djournal.death.verify=true` to read player data, entity UUIDs and both locks. That pair interrupts the receipt. For a separate pair, add `-Djournal.death.saved=true` on both starts to interrupt the final audit after the receipt commits. Add `-Djournal.death.spare=true` on both starts to test an occupied destination and a spare stack in a separate slot. |
| `SurvivalPickupAuditSmoke` | `-Djournal.pickup.trail=true` follows a merge and withdrawal. Add `-Djournal.pickup.intervene=true` in a fresh copy to exercise an observed substitution. |
| `CoreProtectMixedBasinReference`, `StemcraftRoofedBasinReference` | `-Dstem.parity.step=true` selects the two-height channel. Use `-Dstem.parity.lower=true` instead for lower-source withdrawal. Compare each direction with its separate native control. |
| `CoreProtectFloodReference`, `StemcraftFloodReference` | `-Dstem.parity.washed=SOUL_TORCH -Dstem.parity.flood-drops=true`. For the standalone three-block case add `-Dstem.parity.multi-washout=true -Dstem.parity.second-spill=separate`. Add `-Dstem.parity.flood-lose-drop=true` for refusal. |
| `FawePotJournalIntegration`, `FaweSkullSoundJournalIntegration` | Use FAWE 2.16.3. Default pot run checks contents, side order and neighbour. Use `-Djournal.fawe.zombie=true` for the standing zombie head. |
| `StemcraftFrogRevivalReference` | Default checks warm and cold variants, a missing orb and a changed spawn. Use `-Djournal.mob.panda=true` for visible and hidden brown genes, missing XP and a changed hidden gene. |
| `CoreProtectMobRevivalReference`, `StemcraftMobRevivalReference` | `-Djournal.mob.collected=true` compares a sheep death after native pickup into a matching stack and XP collection. |
| `StemcraftDoorSettlementReference` | `-Djournal.door.bed=true` on both starts. Add `-Djournal.door.verify=true` on restart. Use a separate pair with `-Djournal.door.unproved=true` on both starts to withhold the receipt. |

### Creative build, rollback and undo

Compile `CreativeBuildScene.java` and `CreativeBuildEdit.java` with each of
`CoreProtectCreativeBuildReference.java` and `StemcraftCreativeBuildReference.java`
using Paper's mapped server classes and FAWE 2.16.3 on the compile classpath.
Package the shared classes with the chosen entry point. Run each mode on
a fresh server for each plugin. Only install an editor for the editor modes
and add its plugin name to the fixture's dependencies.

| Mode | JVM option | Editor dependency |
| --- | --- | --- |
| Native Creative breaks | None | None |
| Native Creative placement | `-Dstem.parity.place=true` | None |
| Synchronous editor clear | `-Dstem.parity.worldedit=true` | WorldEdit 7.4.6 |
| Asynchronous editor clear | `-Dstem.parity.fawe=true` | FastAsyncWorldEdit 2.16.3 |

Both entry points compare exact block data at 96 positions, a neighbouring
brick block and nearby dropped items. Editor runs must log
`BUILD_EDIT_CLEARED_96`. Check for both `CP_CREATIVE_ROLLBACK_96_EXACT` and
`CP_CREATIVE_RESTORE_96_EXACT` on the reference server. STEMCraft must emit
`STEM_CREATIVE_ROLLBACK_96_EXACT_STALE_REFUSED` and `STEM_CREATIVE_UNDO_96_EXACT`.
The latter run includes an intervening block change after preview and a
fresh confirmation after the test change is removed.

### Ordinary rollbacks across clean restarts

Use the native Creative break mode above. Keep the world and database together
between boots and use separate directories for CE 25.0 and STEMCraft.

1. Start each server with `-Dstem.parity.restart=seed`. Wait for shutdown and
   copy the stopped STEMCraft directory for the recording gap test.
2. Restart each with `-Dstem.parity.restart=rollback`. Neither fixture reseeds
   the world. Check the usual reference rollback and restore markers. On
   STEMCraft check `STEM_RESTART_CHECKPOINT_PREVIEW_96` and
   `STEM_CREATIVE_ROLLBACK_96_EXACT_STALE_REFUSED`.
3. Start STEMCraft a third time with `-Dstem.parity.restart=undo`. Require
   `STEM_CREATIVE_UNDO_96_EXACT`.
4. Start the copied STEMCraft directory with `-Dstem.parity.restart=gap`,
   check that auditing switches off and on, then restart with
   `-Dstem.parity.restart=blocked`. Require `STEM_RESTART_CAPTURE_GAP_REFUSED`.

For Survival, run the standalone damage fixture below in a fresh directory
with `-Dstem.parity.history=seed` and then `-Dstem.parity.history=rollback`.
Check `STEM_SAVED_DROPS_16`, `STEM_DAMAGE_ROLLBACK_16_EXACT_STALE_REFUSED`
and `STEM_DAMAGE_UNDO_16_EXACT`. Keep the saved item list beside the database.

### Survival damage, explosions and saved results

Compile `DamageScene.java` with `CoreProtectDamageReference.java` or
`StemcraftDamageReference.java` against the mapped server classes. Package
the shared class with the selected entry point. Each fresh run uses a
16-block build and compares the actual blocks, a neighbour, inventory slots
and item entities. Use one mode per fresh world.

| JVM option | Expected result |
| --- | --- |
| `-Dstem.parity.collect=true` | Both plugins repair the blocks and undo the repair while preserving a native pickup merged with seven cobblestone and all 15 loose stacks. STEMCraft uses explicit `drops:keep`. |
| `-Dstem.parity.blast=true` | A normal-yield TNT explosion clears 16 wool blocks. Rollback and undo leave the original loose stacks in place. |
| No option, STEMCraft | A normal rollback reclaims all 16 witnessed loose drops. |
| `-Dstem.parity.replace=true`, STEMCraft | Replacing one original with a byte-identical new item invalidates the entire confirmation. |
| `-Dstem.parity.deposit=true`, STEMCraft | A native chest transfer merges the pickup into an existing chest stack. Check the original UUID trail and unchanged chest and player slots after block repair and undo. |

For the two interruption cases use a separate disposable JVM per run.
Set `-Dstem.parity.interrupt=before` or `-Dstem.parity.interrupt=after`.
The STEMCraft fixture rolls back the SQLite transaction at the selected
stage and halts the test JVM with exit code 72. Restart that same disposable
world and database with the same option plus `-Dstem.parity.restart=true`.
Expect `STEM_DAMAGE_NO_RECEIPT_LOCKED` or `STEM_DAMAGE_RECEIPT_COMPLETED`,
respectively, and `STEM_DAMAGE_RESTART_UNCHANGED_16` in both cases.

For the three-level channel run `CoreProtectMixedBasinReference` and
`StemcraftRoofedBasinReference` with `-Dstem.parity.cascade=true`. Add
`-Dstem.parity.lower=true` for the other source. The STEMCraft fixture
compares 135 positions with a second channel drained by native bucket pickup.

For an adult tamed horse use `-Djournal.mob.horse=true` with
`CoreProtectMobRevivalReference` and `StemcraftFrogRevivalReference`.
The latter checks two coats, owner, riding attributes, health, missing XP,
saddle exclusion and an owner change during spawning.

### Additional native coverage

Run each variant in a fresh disposable directory on Paper 26.3-273.
For the reference variants install CoreProtect CE 25.0 only on the reference side.

| Entry point | JVM options | Check |
| --- | --- | --- |
| `CoreProtectDamageReference` and `StemcraftDamageReference` with the updated `DamageScene` | `-Dstem.parity.materials=true`, then also `-Dstem.parity.blast=true` | Compare all 16 positions before damage, after repair and after undo. The blast footprint is measured from the damage, since some blocks survive. |
| `CoreProtectMixedBasinReference` and `StemcraftRoofedBasinReference` | `-Dstem.parity.cascade=true -Dstem.parity.depth=4`, then also `-Dstem.parity.lower=true` | Record both reference water profiles. Verify that both standalone selections match the independent Paper control after 300 ticks and reject a changed roof. |
| `StemcraftWidePistonReference` | `-Djournal.piston.mixed=true` | Compare the log axis and wool colour in the complete moved area. |
| `StemcraftLogFireReference` | `-Djournal.fire.wool=true` | Verify both wool colours and refusal with adjacent untracked fire. |
| `BuildingBlockCatalogue` | No flags | Check every listed state in an empty Paper cell and require `STEM_BUILDING_CATALOGUE_PASS`. The reported count combines legacy deepslate and its vertical form. |
| `ClickDepositLoopback` | `-Djournal.barrel=true` | Run the six native deposit, merge, residual and stale cases. Check both inventories. |
| `CoreProtectMobRevivalReference` and `StemcraftFrogRevivalReference` | `-Djournal.mob.donkey=true` or `-Djournal.mob.mule=true` | Compare species, owner, attributes, original drops and XP. Refuse a saddle, pack chest, missing orb or changed owner. |
| `FaweSkullSoundJournalIntegration` | `-Djournal.fawe.head=SKELETON_SKULL` | With FAWE 2.16.3, restore the original unset sound and compare the neighbouring skull. |
