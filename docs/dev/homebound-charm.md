# Homebound Charm and item-use ScriptBlocks

The bundled `stemcraft-homebound` data pack defines the 16×16 Homebound Charm,
its Java and Bedrock texture, and a shapeless recipe (oak planks, red wool,
and a copper ingot). The public item ID is `stemcraft:homebound_charm`.
The charm isn't consumed, has no economy price configured, isn't bound,
and can be dropped or put in a container normally.

Right-click with the charm in the main hand in a `survival*` world. Movement
or damage during the three-second warm-up cancels use. Switching worlds,
teleporting, logging out or dying also cancels it. The item must still be in
hand when the cast finishes. The script looks up the current world's saved
bed and asks Paper for a valid landing; it does not use world spawn, a bed
in a different world, or a respawn anchor. The one-minute cooldown only
starts when the teleport succeeds. Cooldowns survive reconnecting to the
same running server, but not restarting it.

The generic `death-drop: false` item setting suppresses death drops
before STEMCraft's graves copy them. It doesn't remove an item already
retained by Keep Inventory. The optional `homebound-rollout` and
`homebound-respawn` grants are defined in main config and ship explicitly
disabled. Enable them intentionally when ready:

```text
/itemgrants enable homebound-rollout
/itemgrants enable homebound-respawn
```

The one-time entry grant covers existing and new players; the independent
respawn grant replaces a missing charm. Neither creates an overflow drop.

## Headless ScriptBlocks profile

The declared `item-use` policy (worlds, delay, cooldown, cancellation)
is separate from the script. The config's script maps one-to-one to the
blocks: `item-use` supplies `event.player`, `has-respawn-point` is a
boolean test, `respawn-point` is a location, and `teleport` and `tell`
are actions. `tell.type` is optional and defaults to `info`; other
values are `success`, `warning` and `error`. It changes the message
style, not the interpreter's control flow.

This is a bounded server-side profile, not a general YAML scripting
engine: no commands, arbitrary execution or editor dependency. Whole scripts
are validated before activation, including both sides of an `if`.
Server logs name the pack file and the failing block/input. A malformed file
on reload keeps its last working script definitions; a bad block keeps the
last working definition for that item, leaving other valid scripts available.
With no previous script, the use action remains inactive. Explicitly
disabling a pack removes its scripted definitions. No data pack is
silently rewritten. Runtime action failures are logged once per item and
block per reload and do not start the cooldown.

For a client smoke test, check the icon and right-click behavior on both
Java and Bedrock, with and without a valid bed. Also try moving, taking damage,
switching slots during the warm-up, and losing or blocking the bed.
