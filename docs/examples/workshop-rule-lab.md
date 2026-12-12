# Workshop Rule Lab

Copy the example `workshop-rule-lab` folder to the rehearsal server's
`plugins/STEMCraft/data-packs/` before startup. It includes two editable
items. In **Items** you can also start from the Healing Aura or Miner's Luck
template. In either item, the **Rules** panel shows a stack of editable blocks.
The potion details control how long its code stays active. Event hats
choose when to run a script. The break hat starts the event; insert an
`if` block from Logic to filter the block, the tool, or both.
Drop `OR` or `AND` on a comparison to connect two comparisons. Each can
read either `block broken` or `tool used` and test an exact Minecraft
material or a category such as Ore.

Pick a category in the Blockly toolbox, then drag the blocks you need into
the workspace and snap actions inside an event. Drop unwanted blocks in
the trash or select them and press Delete. Use Fullscreen to expand the
workspace, and use Blockly’s zoom buttons to adjust the view.
The plugin runs validated block data; it does not execute JavaScript or
commands entered in the editor.

To give yourself the example potions in Minecraft, with permission to use
the STEMCraft give command:

    /give @s stemcraft:lab_healing_aura
    /give @s stemcraft:lab_miners_luck

Try the aura with a second player who is missing health. It follows the
drinker, heals other players once per second, and won't stack with other
auras on the same target. Try Miner's Luck on gravel or ore. It duplicates the ordinary item
drops from the block, not XP, Silk Touch ore blocks, or extras created
by loot tables.

`web-server.editor.auth-type: none` enables the full browser editor on
the server Mac without sign-in. It requires a listener bound to
`127.0.0.1` and a blank public URL. Local users and programs should be
trusted whenever that setting is enabled. Switch back to `code` for a
local sign-in or `link` for private editor links. Keep `link` for
production; no-login mode is not a LAN or Internet deployment option.
