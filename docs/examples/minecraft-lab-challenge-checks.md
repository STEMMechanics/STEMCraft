# Minecraft Lab: 50 ScriptBlocks play-throughs

Use the Dev server only. These are acceptance checks, not claims that each
challenge has been played in Minecraft. Use separate workshop worlds or packs
and two non-admin accounts. Check a normal item, a different item ID, and a
second player wherever a test depends on identity.

## Facilitator setup

- Enable the pack you are testing, including the exact custom item or mob IDs.
- Install the matching Citizens bridge for NPC experiments. Its
  `workshop-tour-worlds` setting is a list of exact world names. Start with two
  workshop worlds only. Arrivals use the configured Minecraft world spawn and
  require loaded, clear footing.
- The floor and stage actions are opt-in. The plugin's `scriptblocks` section
  starts empty. Add wool floor tiles as `"world,x,y,z"` and redstone lamps as
  `"world;x;y;z"` under `workshop-floor-tiles` and `stage-lamps`, respectively.
  Grant floor and Creative placement permissions only in the test environment
  (`stemcraft.scriptblocks.floor`, `stemcraft.scriptblocks.place`). The floor action
  writes the original tile to a recovery record, restores on a timer and can
  recover after an interrupted server session without overwriting a new block.
- Give only test hosts `stemcraft.scriptblocks.round.host`. Different arenas
  in the same world need different round keys. Rounds are temporary and
  isolated by world and key. Choose one permission-free badge for #48 and
  allow it in `entitlements.scriptblocks-badges`.

| # | Project | Play-through and boundary to check |
|---|---|---|
| 01 | Pocket Party | Use a custom emerald for a nearby chime and sparkles; a vanilla emerald does nothing. |
| 02 | Apple Pie Picnic | Set hunger and recipe in the pack; compare to a normal pie. |
| 03 | Flower Boots | Armour walk gives old and new location; turn in place, walk off grass and remove the boots. |
| 04 | Diver’s Helmet | Set air while equipped; remove helmet under water and watch the bubbles. |
| 05 | Cloud Boots | Cancel fall damage by cause, but not cactus damage. |
| 06 | Lifesteal Sword | Heal by applied damage, cap at full health; try a cancelled hit. |
| 07 | Homeward Charm | Use a valid bed in the same world; also try without a bed. |
| 08 | Miner’s Luck | Loop over ore drops for 30 seconds; try a bare hand, stone and expiry. |
| 09 | Medic’s Lantern | Compare main scoreboard team and health while holding the lantern; walk in and out of range. |
| 10 | Grapple Pearl | Launch the exact custom pearl; pull a short distance to impact without vanilla teleport or pulling through a wall. |
| 11 | Super Zombie | Spawn one custom ID, count nearby instances, toggle sunburn, and add 15 emeralds on death. The count is limited to the loaded arena. |
| 12 | Chicken Jockey Parade | Make a baby zombie mount a chicken, tag it and dismount it from a bell event. |
| 13 | Snow Golem Gardener | Navigate to a marker, check arrival by distance, and plant only in a clear spot above grass. |
| 14 | Shy Sheep | Use a nearby-player count to switch an owned sheep between white and blue. Try leaving one player nearby. |
| 15 | Rescue Wolves | Spawn and tag three wolves; ring the bell and count nearby loaded wolves with that tag. |
| 16 | Slime Surprise | Tag a family; descendants inherit the group on split. Check size before adding the cookie to pending drops. |
| 17 | Skeleton Archer School | Count real launches, including misses, and replace the bow when that skeleton’s own counter runs out. |
| 18 | Frog Taxi | Combine the NPC choice, frog, mount and navigation blocks; test early dismount. |
| 19 | Chicken Treasure Map | Choose one marker with bounded random maths, then use the same choice for the tagged chicken and its clue. |
| 20 | Friendly Fireflies | Bring calm, glowing, tagged mobs to a lantern at sunset; remove owned tagged mobs at sunrise. |
| 21 | Recycling Pickaxe | For a custom tool, change only cobblestone in the pending drops, inside the test area. |
| 22 | No-Litter Glass | Clear pending drops, not the world block; verify with Silk Touch. |
| 23 | Lucky Gravel | Use a 1-in-4 random test and replace the pending stack; try multiple breaks. |
| 24 | One-Cookie Chest | Put one real cookie inside. Transfer it from the opening event and branch on success. Try two visitors and a full inventory. |
| 25 | Blast Detective | Loop over affected block objects and count stone; do not use the explosion’s source type as the block type. |
| 26 | Rainbow Bridge | Use facing location, offsets and Place if empty. Confirm protected or occupied squares are unchanged. |
| 27 | Magic Refill Tile | Check the step location and whether the player already carries a torch; grant only one if it fits. |
| 28 | Treasure Compass | Check world before rounding distance to a fixed chest. |
| 29 | Build a Doorbell | A real bell triggers two independent one-second flashes without stacking; no redstone mutation. |
| 30 | Drop Rescue | Move the original named dropped item after it settles; normal lookalikes stay put. |
| 31 | Cindy’s Welcome | Say the greeting privately to the event player; use their name and keep a bystander nearby. |
| 32 | Password Goblin | Ask in a private dialog. Lowercase and trim the reply, then compare. Try a stale or cancelled dialog. |
| 33 | The Unfair Shop | Trade one emerald for a cookie; missing funds or lack of space leaves everything as it was. |
| 34 | Lost Cat Quest | Set progress on NPC click, update it on the named mob click, and consume it once on the return visit. |
| 35 | World Tour | Offer only configured workshop worlds; try two arrivals and confirm an unlisted staff world has no button. |
| 36 | The Riddle Clock | Compare the NPC world’s time before speaking. Change time in a different world and check it has no effect. |
| 37 | Team Post Office | Filter online players by actual scoreboard team; Tell the filtered list once per player. |
| 38 | Quest Card Maker | Use a typed My Block and convert the number to text before joining the clue. |
| 39 | Museum Audio Guide | Use private NPC speech and a sound only to the clicker; track two visitors with separate progress. |
| 40 | Choose Your Adventure | Offer two options; use the choice reply to branch, and clear the player progress to restart. |
| 41 | Footrace Checkpoints | Record start time; require checkpoints in order; compute elapsed seconds. Skipping a pad must not finish the race. |
| 42 | Dodge the Falling Floor | Use three allowlisted wool tiles, pick one with random maths, warn and hide that tile briefly. Confirm timer and restart recovery. |
| 43 | Rainbow Arrow Gallery | Mark a real custom arrow impact, flash the target and score for its shooter’s round only. |
| 44 | Mirror Shield | Use damage from a mob while holding or blocking with the custom shield. Verify cactus/fall exclusion and no reflection loop. |
| 45 | Bed Bounce Arena | Use the landing event and a location match; walking must not bounce and one landing should bounce once. |
| 46 | One Village, Two Teams | Use the round’s team reporter and location to count only the right wool in the right zone. |
| 47 | Potion Tag | Use activation and expiry; two players finish independently even if they stand still. |
| 48 | Reef Ranger Rescue | Use visit variables and distinct checkpoints, then award an approved badge. Leaving clears unfinished visit progress. |
| 49 | Pop-up Festival | Switch the allowed lamps at sunset and off at sunrise. Tell only players in that world; confirm no duplicate that evening. |
| 50 | The Lab Reset Button | Host owns the named round; a button resets its scores and sends only those players to its safe start. Try as a guest and reset twice. |
