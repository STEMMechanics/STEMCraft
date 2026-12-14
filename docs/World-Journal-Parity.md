# Standalone World Journal: CoreProtect parity verification

CoreProtect is a test oracle, not a dependency. Pin comparisons to
[CoreProtect CE 25.0](https://github.com/PlayPro/CoreProtect/releases/tag/v25.0)
and Paper 26.3-273. Use isolated worlds with identical layouts and recorder
settings, start from a clean snapshot for each operation, and check the
actual final block states, inventory and dropped entity counts. A reported
rollback row count is not evidence that the blocks were restored.

## Verified reference cases

| Case | CoreProtect 25.0 reference | Standalone evidence |
| --- | --- | --- |
| Straight normal piston push, then de-power | Two #piston changes; gold moved back to source, destination cleared | Same final world on real Paper through `/world audit piston operation:<id>` then `confirm`; exact-state recheck retained |
| Sticky piston pulling one plain block | Clears the head cell and restores gold two blocks away; base stays retracted | Matched the final cells on real Paper through piston preview and confirm; does not reconstruct the redstone signal |
| Same push with actuator still powered | Two rollback rows reported but the payload stayed displaced and head stayed extended | Preview refuses, no writes. This is an explicit safety difference, not a claim the rollback succeeded |
| Bucket flood washing away a torch | Restores torch and drains tracked wet cells on the tested fixture | Matched dry-world and torch state with block drops disabled; plain floor torch only; normal-drops attribution is still required |
| Hopper push | Native container command removed destination item without restoring the source in the fixture | Existing verified paired-transfer guard maintains total; no attempt to reproduce item loss |
| TNT destroys one chest | Block-only restore re-creates an empty shell; follow-up container restore can duplicate contents while original drops remain | Native zero-yield fixture restored the empty 27-slot shell without changing the five original ingots or their drop entity UUID; default-yield TNT remains unsupported |

## Not yet ready

The draft is not a CoreProtect replacement until the parity suite covers
wider piston geometry and moving block entities, default-drops washouts,
mixed sources and later independent edits, chest and player inventory
transactions and Survival drop provenance, relevant editor tile data, and
rollback/restore lifecycle across restart or interruption. Compare exact
production Paper/FAWE versions before rollout. Reject unproved states instead
of reproducing loss or duplication observed in the reference fixtures.

The source fixtures in `tools/journal-parity/reference` are manual,
disposable-server reference tests; they are not packaged with STEMCraft.
