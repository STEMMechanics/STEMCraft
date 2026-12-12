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

Add labels to make a call read like a sentence. Add typed inputs, then drag a
copy of an input chip from its definition into a block that accepts that
type. Every call has its own input values. Script variables remain scoped to
the current item activation, rather than becoming input variables.

Add **Return** if the reusable block should report a value. Pick the return
type and connect a value. Return ends the current call, including if it is
inside an If or loop. Use the value-shaped call in a matching socket, or keep
the statement call if you don't need its result. If execution reaches the end
without returning a declared value, the event stops with a message.

The consumable editor supports number, text, Boolean, list, location, player,
mob, entity, block, item, world, material, and category input/return types.
Item and block values are snapshots; they cannot modify a live drop stack.
Dropped-item snapshots retain material, quantity and location, not custom
stack metadata. Put **Spawn Mob** directly under an event rather than inside
a reusable definition; its result chip must refer to one specific spawn block.
NPC inputs are not available in the consumable editor.

The workspace root optionally stores a `procedures` list. Each definition has
an `id`, `name`, and `children`, with optional `parts` and `returnType`.
A statement call uses `type: call-procedure`, and a value call uses
`kind: call-procedure`; both reference a definition by `procedure` and bind
`arguments` by input ID. Authored scripts retain their definitions and original
call sites. The compiler validates calls under the caller's event and bounds
the expanded work. Older zero-argument definitions keep working.
