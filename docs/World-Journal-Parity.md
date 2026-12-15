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
| Building block catalogue | Standalone Paper state check | Paper read back 620 distinct block states across 346 materials with no block entities. Bare deepslate maps to its vertical axis. This verifies state representation only. The following two cases test rollback and undo. |
| Mixed Survival build with dry slabs, tuff, basalt, cut copper and glazed terracotta | Restored the original 16 blocks and cleared them on restore | Preview recognised the 16 original drops. Explicit block-only rollback and undo matched every block, the neighbouring obsidian, inventory slots and loose stacks. A changed position blocked confirmation. |
| TNT in the mixed build | Four of the 16 blocks broke. Rollback and restore matched the pre-blast and post-blast states. | Four blocks also broke in the standalone run. All 16 positions matched both snapshots, including the 12 surviving blocks. The original loose item entities were unchanged. |
| Four consecutive one-block falls between two recorded bucket sources | The top selection left flowing water after 60 ticks. The lower selection cleared the bottom three cells. | Both selections matched a separate native bucket pickup across all 273 sampled cells once settled. A waterlogged roof inserted after preview blocked confirmation. |
| Twelve-block slime push carrying an oriented oak log and blue wool | Additional standalone piston test | All 25 recorded positions formed one operation. The powered piston blocked rollback. After de-powering, 24 writes restored the exact area. |
| Fire burning cyan and orange wool | Standalone native fire test | The linked incident restored the original wool colours. Nearby unattributed fire blocked confirmation and left the area unchanged. |
| Same-shape skeleton skull in FAWE 2.16.3 | Standalone editor test | Restored the original unset note-block sound and preserved a neighbouring skull with a different sound. Additional head and wall variants have codec tests only. |
| Creative player breaks a 96-block build | Rollback restored all 96 states and restore cleared the build | Before this fix all 96 recorded breaks were skipped. Preview, confirm and undo now match both worlds, including 24 oriented logs. Changing one cell after preview blocked the entire confirmation. |
| Creative breaks, shutdown, then rollback after restart | CE 25.0 restored all 96 states and cleared them on restore after reloading the world | Paper 26.3-273 loaded the damaged build without reseeding. A checkpoint preview covered 96 positions. A stale confirmation preserved a new diamond block. A fresh rollback restored all 96 states. Undo after a second restart cleared the build. The brick neighbour and drop count stayed unchanged. |
| Recording disabled then re-enabled between restarts | Standalone gap protection | The earlier 96 changes stayed in history. Preview and confirmation refused to write across the gap. |
| Survival breaks followed by a clean restart | Standalone restart of the 16-block loose-drop case below | Automatic reclaim offered no confirmation. Explicit `drops:keep` restored all 16 states. Undo cleared them again. All 16 original item UUIDs and serialised stacks matched across the restart and both edits. |
| Creative player places the same build | Rollback cleared the build and restore returned all 96 states | Native item placement, rollback and undo matched. The adjacent bricks remained in place and no item entities appeared. |
| WorldEdit 7.4.6 and FAWE 2.16.3 clear the same build | Each editor run restored all 96 states on rollback and cleared them again on restore | Separate standard and asynchronous sessions attributed the edits to the player. Both matched the full palette and air states, kept the neighbour intact, created no drops and rejected a stale preview. This covers one chunk. |
| 16 Survival breaks followed by a merged pickup | Restored all blocks then cleared them on restore. The eight cobblestone in the player slot and all 15 remaining drops stayed unchanged. | Explicit `drops:keep` matched both states, including the log axes, deepslate, inventory slots and loose stack UUIDs and contents. A stale confirmation wrote nothing. |
| Same pickup deposited into a chest before repair | Standalone transfer and block repair test | Pickup UUID linked to the deposit. Seven existing cobblestone plus one pickup merged with three in the chest. Repair and undo left all 11 there, the player inventory unchanged and the other 15 drops intact. |
| 16 Survival breaks, all original drops loose | Existing reference retains loose drops | Default rollback reclaimed 16 verified original items and restored all 16 blocks. A byte-identical substitution with a different UUID after preview prevented every write. |
| Normal-yield TNT blast destroying 16 wool blocks | Restored all blocks and cleared them on restore while retaining loose drops | Explicit block-only repair and undo matched all block states. The original stack identities, contents and the obsidian neighbour were unchanged. |
| Two bucket sources and two successive falls across three levels | Removing the top bucket left level 8 at the bottom fall. Removing the bottom bucket cleared the bottom three cells. | Both selections matched all 135 positions of a separate Paper channel after native withdrawal. The bottom fall became level 2 after removal of the upper bucket. The upper flow continued when the lower bucket was removed. A waterlogged roof invalidated confirmation. |
| Adult tamed donkey and mule, no attached chest | Both returned with jump strength 0.72, AI enabled and a different owner. The original item and XP orb remained for each animal. | Two variants of each retained the original owner, jump strength, speed and health attributes. A saddle, attached chest, missing orb or changed owner prevented completion. |
| Adult tamed horse | Restored chestnut coat, markings and 0.72 jump strength. Owner did not match the test player. Health was 25, AI was enabled and original loot and XP remained. | Chestnut and grey horses retained owner UUID, markings, speed, jump, health, AI, age lock and name. Both original rewards were reclaimed when present. Missing XP, a saddle or a changed owner prevented restoration. |
| Abrupt exit after the 16-block reclaim | Standalone recovery tests | The same saved blocks and absent item UUIDs were observed in both restarted worlds. With a committed receipt, confirmation finished one audit without edits. Without it the lock remained and no completion was written. |
| Straight normal piston push, then de-power | Two #piston changes; gold moved back to source, destination cleared | Same final world on real Paper through `/world audit piston operation:<id>` then `confirm`; exact-state recheck retained |
| Sticky piston pulling one plain block | Clears the head cell and restores gold two blocks away; base stays retracted | Matched the final cells on real Paper through piston preview and confirm; does not reconstruct the redstone signal |
| Ordinary piston pushes a lateral payload via slime or honey | Both two-block assemblies returned their original blocks and cleared moved destinations after de-powering | Matched all four affected cells in separate native slime and honey fixtures; rejected the powered preview |
| Sticky piston retracts a lateral slime payload | Both moved blocks returned to their original positions after de-powering | Real Paper matched all four cells; the settled actuator remained retracted |
| Maximum native 12-block slime payload with a laterally broad footprint | Not compared with CoreProtect at this size | Paper journaled all 25 footprint rows, refused while powered, then restored 24 changed positions; all 560 compared cells matched a pristine control |
| Same push with actuator still powered | Two rollback rows reported but the payload stayed displaced and head stayed extended | Preview refuses, no writes. This is an explicit safety difference, not a claim the rollback succeeded |
| Bucket flood washing away a torch | Restores torch and drains tracked wet cells on the tested fixture | Matched dry-world and torch state with block drops disabled; the normal-drop case below checks provenance separately |
| Ordinary Survival stone break, original cobblestone still present | Restored the stone and left the original cobblestone item | Actual Paper player break, exact drop event and journal confirm restored stone and reclaimed only that original entity. Removal before confirm refused without writing |
| Native pickup of the original Survival drop | Not compared for this pickup sequence | Attempt and pickup callbacks run before insertion, both for an empty slot and for a merge. An inventory API edit away and back to identical bytes in the same tick was not observed by the slot event, so later item ownership cannot be proved from these events and bytes. Reclaim refuses after pickup |
| Verified one-item Survival drop pickup | Not compared for this intake path | Native Paper recorded exactly one item entering an empty slot or merging into an existing stack; both receipts persisted in SQLite. An unrelated inventory change suppressed the receipt. This is audit only, not later inventory custody or rollback. |
| Attributed multi-event fire burns axis-specific ordinary logs | Not compared with CoreProtect for these log orientations | Native Paper burned two different logs; unrelated nearby fire caused refusal without writes. Once isolated, rollback restored both axes and the ignition site; all 2,016 cells matched the original snapshot |
| Saved 12-block piston rollback, then interrupted audit commit | Standalone interruption safeguard | After abruptly terminating the disposable Paper JVM, all 560 sampled block states still matched the pre-piston snapshot. The saved result reconciled without triggering the piston or writing blocks again |
| Pickup after the ground item has been consumed | Not compared for this native event ordering | Paper's removal event has the pickup cause and already sees the inserted stack. That still cannot establish later custody: the same native slot object can change in place and return to identical data without a slot update. No reclaim after pickup is attempted |
| Normal bucket flood washing away one floor torch | Restores the torch and drains the spill, but leaves its original torch drop on the ground | Same final block states; reclaims precisely the original live torch entity. A physically separate second spill stays wet. Missing, collected, merged or unverified drops cause refusal |
| Normal bucket flood washing away one poppy | Same final source, flower and dry cells; original flower drop remains | Same final block states on real Paper; reclaims the exact unmodified original poppy only |
| Native bucket flood washing away an ordinary or soul wall torch | Not compared for this directional washout | Native rollback restored exact facing and five positions for each torch and reclaimed only the original ground item. It left a separate source intact, refused a removed supporting wall and never seized a lookalike drop. |
| One isolated open waterfall across a flat stone floor | Not compared for this geometry | Native Paper drained all 152 recorded cells and matched a separate vanilla source-removal control; no walls confined the spill. Other open, mixed, or waterlogged geometries are not covered by this result |
| Two observed buckets overlap in a straight enclosed basin | CoreProtect left the second source in place but left three cells dry at the fixture checkpoint | Basin rollback retained the second source and restored all five water levels to the single-source vanilla result. Opening a wall after preview caused refusal without any rollback writes |
| Two buckets overlap in a 12-cell branched enclosed pool | A straight basin comparison is listed above; not compared for this branch | Matched all 12 cells against an independent single-source Paper control, including drying the branch tip beyond reach. A breached wall refused at confirmation |
| Three observed bucket sources in one enclosed pool | Not compared for three sources | Native rollback kept both other sources and matched the exact separate two-source control in all 12 cells |
| Two native bucket sources in a roofed single-level culvert | Not compared for roofed geometry | The unpatched journal refused the intact stone roof. The new rollback matched all 63 cells of an independent native bucket-drained control, kept the other source, and refused a waterlogged roof introduced after preview. |
| Direct bucket waterlogging of top/bottom oak slabs, with connected channel flow | Not compared with CoreProtect for slabs | Native bucket placement and journal rollback matched vanilla bucket withdrawal for both slab orientations and every observed channel cell |
| Direct bucket waterlogging of top/bottom straight oak stairs | Not compared with CoreProtect for stairs | Native Paper restored exact stair half, shape and facing plus both observed flow positions, matching vanilla bucket withdrawal. An unobserved neighboring source caused refusal; a separate observed source remained unchanged. Corner stairs were not tested. |
| Middle source with two adjacent surviving sources | Not compared with CoreProtect for source conversion | Native Paper recreated the selected source with conversion enabled, so preview refused. With conversion disabled, journal output matched vanilla levels |
| Other overlapping sources | Not claimed | The isolated-spill command still refuses mixed sources, and basin rollback refuses geometry it cannot prove |
| Hopper push | Native container command removed destination item without restoring the source in the fixture | Existing verified paired-transfer guard maintains total; no attempt to reproduce item loss |
| TNT destroys one chest | Block-only restore re-creates an empty shell; follow-up container restore can duplicate contents while original drops remain | Native zero-yield fixture restored the empty 27-slot shell without changing the five original ingots or their drop entity UUID; default-yield TNT remains unsupported |
| Saved empty chest shell after a zero-yield destruction record | Standalone interruption safeguard | Native Paper restart kept the exact west-facing empty shell and original five ingots in their original ground entity. Renaming the empty chest after preview refused even with identical inventory bytes. An exact shell and committed receipt reconciled audit only; no receipt stayed locked. |
| Saved Survival block restore and original item reclaim, then audit commit failure | Standalone interruption safeguard, not a CoreProtect behavior comparison | Across a disposable Paper restart, the exact restored block and absence of the original item matched the receipt. Confirming recovery wrote only audit records, with no world replay |
| Native chest-to-hopper pull and saved audit recovery | Not compared for this failure or capture ordering | Paper's move callback temporarily shows one item in the source slot. The earlier matching physical search snapshot preserves the true count of 15. The journal reverses the conserved pair and can reconcile its saved outcome without moving the item again |
| Interrupted plain-block rollback across restart | Not compared; this recovery lock is a standalone journal safeguard | Explicitly cancel a recent proved plain-block intent, restore only the applied cells, flush the world save and audit releasing the lock. Player, tile and drop recovery stays locked |
| Saved native gravel move rollback with failed audit transaction | Standalone interruption safeguard | Actual Paper gravel fell and produced a linked two-position history entry. After its rollback and restart, exact restored state reconciled audit only. Removal of support after preview refused without writing; no receipt stayed locked. |
| Saved paired oak door restoration with failed audit transaction | Standalone interruption safeguard | A native Paper restart preserved the exact two halves and an unrelated neighbor. An edit after recovery preview refused; restoring the exact result let the journal finish audit only. A second run with no committed receipt stayed locked despite identical world data. |
| FAWE same-shape plain sign paste | Reference parity not yet assessed for FAWE tiles | Real FAWE 2.16.3 paste on Paper 26.3-273 produced one reversible SQLite row. Audit rollback/confirm restored both plain text faces, dye, glow and wax and recorded completion |
| One Survival player ↔ chest shift-click | Not compared for player-held inventory; the earlier hopper fixture only covered containers | Real Paper player and chest Inventories with a synthetic accepted click: both directions conserved exact named items through audit preview/confirm. A later edit revoked the witness even when the slot bytes changed back |
| Shift-click filling two partial stacks and a new slot | Native chest rollback restored 15 named items without debiting the player's existing 140 | Native two-sided rollback conserved the original total and restored exact source/destination slots in both directions |
| Double-click collection from three slots in one ordinary chest | Not compared for this cursor lifecycle | Native click and normal close restored 12+7+13 named items to the original slots. Collections that also took player stock refused |
| Survival player ↔ single chest number-key swap | Not compared for this player inventory case | Paper's real packet handler with an embedded player performed a number-key swap; journal preview and confirm restored both named stacks exactly and left an unrelated slot unchanged. Offhand was tested separately below |
| FAWE same-shape styled literal sign paste | Not compared for styled FAWE tiles | Native FAWE/SQLite preview and confirm restored nested literal text, named and RGB colours, explicit decorations, both faces, dye, glow and wax. Interactive/filter differences and unknown styles remain blocked |
| Exact hotbar or offhand chest swaps, including an empty slot | Not compared for this player inventory case | Actual native packet handling and SQLite preview/confirm restored five occupied/empty slot variants, preserving exact named items and unrelated slots |
| Deliberate mob spawn and observed death | CoreProtect includes entity history and some entity restoration | Native Paper entity audit found one egg-reason cow spawn and its later death under the same UUID, ignoring a natural-spawn decoy. See the separate bounded removal command below |
| Saved admin mob removal with failed audit transaction | Standalone interruption safeguard | Native Paper saved exact cow removal, then the disposable JVM stopped before the audit could finish. The next process verified its original entity chunk and finished only the audit, without disturbing two other mobs or creating drops. Removing a pig without a committed receipt stayed locked after restart despite the UUID being absent. |
| One recently killed named red sheep with native loot and XP | Restored its name and colour, but reset health and AI and left original meat, wool and XP untouched | Native Paper restored the original name, colour, pre-hit health and AI, then reclaimed only the original loot and XP. If loot disappeared after preview, the command refused |
| One adult equipped zombie killed by a player | Not compared for this equipment case | Native Paper restored health, name, AI, speed, and exact sword and helmet, and recovered the original item and XP entities. If the sword disappeared after preview, no mob spawned and remaining loot was untouched |
| Native double-chest shift-click across physical halves | Not compared in this fixture | Real Paper menu packets restored exact player, left-chest and right-chest slots in both directions, including a split across both halves. A change only to the companion half after preview refused without writes |
| FAWE same-shape standing and wall banners | Not compared for banner tiles | Native FAWE wrote one reversible SQLite row and restored exact ordered pattern layers, with an unchanged neighbouring banner unaffected. Name, arbitrary components/PDC, placement orientation and base-colour changes are not supported |
| FAWE ownerless standing player-head note-block sound | Not compared for head sound | Native FAWE wrote one reversible SQLite row; audit restored the original unset sound and left an adjacent head with a different sound untouched. Profiles and unrecognized/custom data are audit-only |
| Saved chest and player inventory rollback, then audit commit failure | Standalone interruption safeguard, not a CoreProtect behavior comparison | Disposable Paper restart reloaded the saved player data and exact chest slots. Recovery refused changed player contents at confirmation, then finalized the audit without moving items once both endpoints matched |
| Native full or partial drag from a proved main player slot into one ordinary chest | Not compared for this cursor lifecycle | Actual QUICK_CRAFT packets into multiple slots and normal close restored exact inventories, including a residual of 12 returned to the player. Mixed destinations and an intervening click remained audit-only |
| Cursor deposit to an ordinary barrel | Standalone storage extension | The same six Paper packet cases passed on a barrel and a single chest. Four successful rollbacks matched all storage slots and preserved the block data. An intervening click prevented capture and a changed slot blocked confirmation. |
| Direct cursor deposit to a single ordinary chest slot, then normal close | Not compared for this cursor lifecycle | Native left-click placement into empty and matching slots, capacity-limited merge, and one-item right-click placement restored exact slots and residuals. Another gesture stayed audit-only; mutation after preview refused without changing either inventory. |
| Tamed wolf and cat killed by a player other than the owner | Not compared for this ownership case | Native Paper restored the original owner UUID, name, collar, variant, sitting, health and permitted sound/AI state. Missing XP, wolf armour or owner reassignment during spawn refused without reclaiming rewards |
| Idle charged and uncharged creepers killed by a player | Not compared for creepers | Native rollback preserved charge, idle fuse, vanilla blast configuration, name, health and AI and reclaimed the exact original gunpowder and XP. It refused an ignited original and removed a replacement primed by a plugin before touching loot. |
| Adult and baby goats killed by a player | Not compared for goats | Native rollback restored exact age, age lock, horn state, screaming, name, health and AI; only the original tracked XP was reclaimed. Missing XP or changed horns during spawn caused refusal. |
| Saved same-shape FAWE banner restore, then failed audit transaction | Standalone recovery safeguard | Native Paper restart preserved exact restored banner and unchanged neighbor; a post-preview pattern edit refused without writes, and the saved receipt could be reconciled without applying the tile data again |
| Recent proved transfer, disconnect then authenticated rejoin | Not compared for this short player-data handoff | In one Paper process a second player instance loaded the one-use marker and exact inventory from Paper's real save file. A stale pre-disconnect preview refused; a fresh rollback conserved both sides. Missing marker, duplicate admission, changed chest and mismatched authenticated UUID refused. Fixture controls the Paper login callback, not a Mojang handshake |
| Whole stack picked up from one chest and returned to one empty or matching partially filled slot on normal close | Not compared for this specific cursor lifecycle | Actual Paper menu packets and SQLite confirmation restored the exact named stack, including unmerging five items from a matching stack of two. Split destinations, intervening clicks, and plugin-triggered closes remained audit-only |
| Survival player death, respawn, four original stacks plus an identical decoy | `co rollback u:DeathFixture t:5m r:#world a:inventory` left the inventory empty and all five stacks on the ground | All 43 slots matched the saved pickaxe, emeralds, helmet, offhand torches and empty slots. Only the four witnessed entities disappeared. A stale preview, a missing emerald stack and repeat confirmation refused. With keepInventory enabled the respawn retained the exact inventory and no return was offered. |
| A new stack arrives after respawn | Standalone inventory test | A second stack of 12 emeralds in the original slot prevented the return. In another slot it survived alongside the 12 returned emeralds and the separate ground stack. A post-preview inventory edit cancelled confirmation. |
| Player picks up a death stack, merges and deposits into a chest | Standalone custody test | Twelve emeralds from slot 8 joined five in slot 1 and two in the chest. Both pickup and deposit referenced the original UUID. Even with the player empty again, confirmation left all 19 in the chest, the identical decoy and the other three drops untouched. |
| Pickup followed by two chest moves | Standalone observation test | Paper picked up one cobblestone, merged it with three in the chest, then withdrew four to hotbar slot 8. Both transfers linked to the pickup UUID. An observed substitution broke the trail even after the original bytes returned. Neither path authorised reclaim. |
| Two bucket sources separated by a one-block descent | Upper channel drained but the lower fall still had level 8 after 60 ticks | All 84 cells matched an independent vanilla control with the lower source retained. The fall became level 2. A changed waterlogged roof refused before any writes. |
| Remove the lower bucket instead | All three lower cells became air while the upper channel remained wet | All 84 cells matched a separate native withdrawal. The upper channel kept feeding the fall and only the lower bucket changed, from source to level 2. |
| Floor soul torch and simultaneous collateral damage | Single soul torch restored with one spare item left on the ground | Restored the torch, poppy and dandelion, removed all three original items and preserved a separate spill. One missing original blocked the entire rollback and left the other two items intact. |
| FAWE 2.16.3 empty decorated pot and ownerless standing zombie head | Standalone editor tests | Restored ordered pot decorations and the unset head sound without changing neighbours. Inserting three emeralds in the pot after preview blocked the write. Inventory, loot tables and unknown pot fields are excluded. |
| Warm and cold adult frogs | Standalone mob tests | Restored variant, age, age lock, name, AI and four health points. Original XP removed. Missing XP or a listener changing the variant prevented restoration. |
| Idle adult panda with two brown genes or a hidden brown gene | Standalone mob tests | Both genes, age lock, health, name and AI matched after revival. The original items and XP disappeared. Missing XP and a changed hidden gene prevented revival without consuming the remaining rewards. |
| Player collected mutton and XP after sheep preview | Restored a red sheep with eight health points and AI enabled. The player kept six mutton and three XP. | Refused revival. The recorded pickup linked the original item to the killed sheep. No extra sheep, no debit of the merged stack or XP, and no change to unrelated items or remaining loot. |
| Interrupted red bed restoration | Standalone recovery test | Restart loaded the west-facing pair and unchanged neighbour. A missing support refused confirmation. Restoring the support allowed audit completion only with a saved receipt. Identical cells without a receipt stayed locked. |
| Player death return interrupted before a receipt | Standalone recovery test | Paper reloaded the exact saved player inventory, no originals and the same decoy UUID. Identical state without a committed receipt left player and world locked. |
| Player death return interrupted after a receipt | Standalone recovery test | Changing 12 emeralds to 11 after preview refused confirmation. With the saved count back in place a fresh confirmation completed the audit once, cleared both locks and left the inventory and decoy untouched. Reusing the confirmation failed. |

## Returning a witnessed player inventory

Use `/world audit entities type:player [world:<name>]` to find the death.
Admins with management permission can inspect the recorded slots with
`/world audit entities operation:<id> [world:<name>]`. SQLite saves the
inventory observed during the death event, including metadata, in the
same transaction as the event. Normal history retention removes both.
The command lists slot numbers, quantities and materials. An unsupported
inventory shape or a snapshot above 128 KiB leaves only the event summary.
Kept inventories and deaths without a complete set of witnessed drops
remain history only. The saved inventory alone never authorises a return.

Preview with `/world audit death-return operation:<id> [world:<name>]` and
use the one-use confirmation link or `/world audit death-confirm world:<name> preview:<token>`.
Both management and rollback permissions are required. The same Survival player
must be online and respawned in the original world, with an empty cursor
and no external menu open. Every original destination slot must be empty.
Items in other slots stay in place. An inventory change after preview cancels
confirmation. Evidence expires after 2,400 ticks. XP stays untouched.

A temporary per-stack marker binds a slot to a spawning entity. The journal
removes the marker at spawn and checks the original UUIDs and exact contents again
at confirmation. Partial keeps, missing stacks, merges, logouts and incomplete
observations prevent a return. Player and world saves are separate operations.

If the saves completed before an interrupted audit, use
`/world audit recovery-preview world:<name>` and review the confirmation link.
The player must be online with the exact saved inventory, and the chunks where
the items were removed must have their entities loaded. Confirmation checks the
receipt, original death record, account, item UUIDs, removal coordinates and
inventory again. It only finishes the audit and releases the locks. Missing
evidence requires manual inspection. The journal never repeats a death return.

Use `/world audit entities type:item [world:<name>]` for pickup details.
The pickup must move a complete, witnessed block drop, player death stack
or mob drop into one slot. Removing one death stack cancels eligibility for
restoration while preserving independent observations of the other drops.
Pickup trails describe whole-stack moves through a single chest for up to
120 seconds. The audit links confirmed transfer operations to the original
item UUID, including moves into a matching stack. A split, expired observation
or visible replacement ends the link. Paper can miss changes between callbacks.
These observations never authorise taking items from a player or chest.

## Removing a witnessed mob spawn

An admin can preview one audit operation with
`/world audit entity-remove operation:<id> [world:<name>]` and confirm with
the link in chat. Paper 26.3-273 fixtures remove only the exact original
cow or pig after a 40-tick review delay, preserve an identical nearby animal,
produce no drops, and reject a named change without removing the animal.
The audit stores an intent before removal and records whether it completed.
A verified, saved removal can finish its audit after restart without removing
anything again. The original entity chunk must be loaded and the exact UUID
absent. With no saved receipt, absence alone does not release the lock.
This does not constitute crash-atomic recovery or a CoreProtect mob parity test.

The command is limited to a witnessed command/egg spawn of an otherwise
unchanged, live adult cow or pig in its original block within 30 seconds.
Changing worlds, unloading, changing the animal, or losing proof causes
refusal. No dead animal is respawned.

## Restoring a witnessed mob death

`/world audit entity-revive operation:<id> [world:<name>]` previews a
recent player-caused death with exact pre-hit and uncollected loot evidence.
The Mob audit page links to the preview when one is available. Confirmation
restores a new entity with the saved state and does not return items to the
player. The UUID changes. It reclaims the original item and XP entities only;
picked-up, merged, missing or changed rewards fail closed. Scope is a small set of passive and hostile mobs without passengers,
conversions, effects or plugin data. Ordinary hostile gear is allowed only
when every equipped item was observed as a separately accounted original
drop. Native fixtures include sheep, equipped adult zombies, adult frogs, idle adult pandas and adult tamed horses, donkeys and mules with empty inventories and no attached chest.
Once rewards enter inventory or the XP balance, matching amounts cannot
identify them. The journal refuses revival even if the total still matches.
An unresolved restore keeps the world rollback lock and reports its mob IDs.
If Paper saved a completed restore, or explicitly rejected a spawn before
anything was written and the original rewards were verified intact, the
journal saves a separate SQLite receipt. After restart,
`/world audit recovery-preview` can reconcile that receipt and release the
lock without replaying the operation or modifying entities. An interruption
before a receipt stays locked.

## Scope of the comparison

Use the actual outcome on CoreProtect CE 25.0 to judge parity. Separate behaviour that the reference supports from deliberate safety differences. For example, the sheep test above shows why a safe refusal after collection is documented separately from missing mob capture. Tracking every future use of a collected item is outside this comparison.

STEMCraft already records chat, commands, joins, departures and kicks through its separate audit service when enabled. These logs are outside the world rollback comparison.

## Cutover workstreams

| Workstream | Remaining limits and differences |
| --- | --- |
| Items and inventories | Offline and partially collected death inventories remain read-only. A recorded pickup trail helps investigation but cannot authorise taking identical items from later holders. |
| World damage | Open overlapping spills, more than four consecutive falls, additional waterlogging and collateral damage, and untested editor block entities remain outside the verified cases. |
| Mob deaths | Pet states, equipment and mob variants have limited coverage. Revival after reward collection is deliberately refused. |
| Interrupted rollback | Verified saved outcomes can complete their audit. An interruption without evidence remains locked for review. There is no automatic replay. |

Mark a workstream complete only when its reference scenarios and regression
checks pass on the supported Paper build and the review records any deliberate
safety differences. Historical CoreProtect record import is not part of this work.

## Not yet ready

The draft is not a CoreProtect replacement until the parity suite covers
larger and multi-axis piston mechanisms and moving block entities, more washed-away block types,
reconstruction of general mixed floods outside small enclosed pools and the tested stepped channels, wider chest and player inventory
transactions and Survival drop provenance, other editor tile data, and
recovery of other interrupted operations. Compare exact
production Paper/FAWE versions before rollout. Reject unproved states instead
of reproducing loss or duplication observed in the reference fixtures.
For a normal washout, exact item proof is retained for up to four minutes,
within the current recording session. Its recovery intent saves the original
drop UUID and item bytes before any mutations. This does not make Minecraft's
separate block and entity saves an atomic transaction across a process crash.
The recovery command lists observed block states without replaying or clearing the pending intent. The undo command can reverse an exact completed plain-block rollback across clean restarts with the usual preview and stale-state checks.

Before removing CoreProtect, check which features moderators actually use against
[CoreProtect's official command reference](https://docs.coreprotect.net/commands/).
Communication and session logging remain in STEMCraft's existing audit service.
No duplicate logging is required for the world journal. This draft has limited
entity and inventory coverage and does not import the CoreProtect database. Keep the
old database and configuration restorable, and verify logging and rollback on
a disposable copy of the actual production setup before switching.

The source fixtures in `tools/journal-parity/reference` are manual,
disposable-server reference tests; they are not packaged with STEMCraft.
