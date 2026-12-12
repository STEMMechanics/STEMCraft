# Reusable ScriptBlocks in consumable items

In a food or potion script, open **My Blocks → Make a Block**, give the block a
name, and put its steps inside **define**. Drag its pink call block under an
event or into another definition. Definitions do not run until called.
Right-click a definition to rename it. Existing calls follow the name change.

My Blocks belong to the script they were created in. They run as part of the
calling event, so the same event restrictions apply to actions and chips in a
definition. For example, only call a block that cancels incoming damage from
the damage event. A reusable block cannot create another event or call itself
(directly or indirectly).

This first version supports command blocks without inputs or return values in
the consumable editor. Put **Spawn Mob** directly under an event rather than
inside a reusable definition; its result chip must refer to one specific spawn
block. Existing scripts without definitions keep their original format.

The consumable workspace root optionally stores a `procedures` list. Each
definition has an `id`, `name`, and `children`; a call has
`type: call-procedure` and `procedure: <id>`. IDs, rather than visible names,
identify calls. The plugin expands the calls in memory and validates the result
against the caller's event before running it. The authored blocks, including
call sites and definitions, are saved unexpanded.
