# Build powers for your gear

Start with blank gear, or open the four named Lab items in the example pack. Try building each power from the blocks first; open the Lab item if you get stuck. Nothing here requires a special block for a specific item.

| Challenge | Build it from blocks | Check it in Survival |
| --- | --- | --- |
| **Lab Diving Helmet** | **Every second while wearing** → **give Water Breathing level 1 for 2 sec**. | Stay underwater long enough to normally lose air. Take off the helmet. The last effect lasts up to about a second, then the air bar starts to fall again. |
| **Lab Soft Landing Boots** | **When you take damage wearing this armour** → **if Damage cause = “fall”** → **cancel incoming damage**. | Try a short drop that normally costs hearts, then take another kind of damage. Only the fall should be blocked. Holding the boots doesn't count. |
| **Lab Lifesteal Sword** | **When this sword deals damage** → **heal [Damage dealt] hearts for me**. Put the hat's number chip into the heal socket. | Start below full health. Try an ordinary hit, an armoured target, and a nearly defeated target. Heal only for the health the hit removes, not the sword's listed attack power. A blocked hit shouldn't heal you. |
| **Lab Healing Boots** | **Every second while wearing** → **for each** player in **other players within [5] blocks of [your position]** → **heal 0.5 hearts for current target**. | Test with two other injured players, one near and one far. Only the nearby player should gain half a heart per second. Try moving or removing the boots. The wearer isn't included. |

For a remix, change the range, healing amount, effect, or damage cause. Save, give yourself the new gear (or re-equip it if needed), and test one change at a time.
