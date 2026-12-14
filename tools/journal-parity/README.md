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
