# MakeCode workshop checks

This is a provisional rehearsal set from the official [MakeCode tutorial catalogue](https://minecraft.makecode.com/tutorials), not a claim that the STEMCraft editor supports every Minecraft Education lesson.

Use the `workshop-rule-lab` example pack and open the three named Lab items in **Items**. Try the examples, then have a participant change a value or swap a block, save, get a fresh copy with the editor's **Give** action or server command, and try again. Use Survival with room in the hunger bar so you can eat the apples. In a shared world, give each participant a separate item or pack to edit.

| Tutorial | ScriptBlocks exercise | Rehearsal |
| --- | --- | --- |
| [Flower Trail](https://minecraft.makecode.com/tutorials/flower-trail) | Eat Lab Flower Trail, then walk: put `Previous position` into `plant [poppy] at`. | Walk on open grass. Flowers should appear behind you, not at your feet. They should stop after 30 seconds. Change the flower and repeat. Turning on the spot must not plant. |
| [Chicken Rain](https://minecraft.makecode.com/tutorials/chicken-rain) | Eat Lab Chicken Rain: `repeat 6 times` and `spawn chicken at offset [your position] by x:0 y:4 z:0`. | Start outside. Count six chicks or chickens; edit the repeat count and try again away from the first group. The MakeCode named chat trigger is not available; eating the item starts the STEMCraft version. Only a few passive mobs are available, with loaded-area and per-player limits. |
| [Super Powers](https://minecraft.makecode.com/tutorials/super-powers) | Eat Lab Super Powers: `give speed` and `give jump boost`, both level 1 for 20 sec. | Check both effects appear and expire. Edit the effect duration, try a different allowed power, and verify it in-game. MakeCode's named chat, special rod trigger, and world-changing parts aren't reproduced here. |

Additional MakeCode tasks that should not be reported as covered yet: Mega Jump (chat trigger + numeric argument + teleport), Super Digger (bounded fill), Fast Forward (change world time), physical block-text activities, and Agent/Builder activities.
