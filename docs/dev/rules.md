# Rules profiles

`STEMCraftAPI.rules()` provides the Rules registry. A `RuleProfile<S,E>`
supplies a WebView field, compiles a source of type `S`, and returns a
validated program that a feature can run with an event context of type `E`.
The profile's host owns event registration, eligibility checks and effects on
the game. It should compile on load or save, not while processing events.

`RuleBlock` is the shared validated block shape, `RuleWorkspace` owns the
common editor format, and `RuleExpressions` owns compound logic. The Blockly adapter gets its root, reporters and block
catalogue from profile metadata. `ConsumableScriptProfile` is the built-in registered profile. Item abilities compile its
programs and invoke them when a player consumes a matching item. The profile
owns consumable script timers and block-drop filters. Items and Loot call the profile
through `rules().consumables()`. The built-in profile ID is `consumables`; the former `potions` lookup remains an alias. Existing `abilities.on-consume` rules and saves use
the same format as before.

The reusable browser workspace lives in `www/assets/rules-editor.js` and
`rules-editor.css`. The consumable, ordinary-item, sword, armour and mob
workspaces supply their own catalogues. Ordinary items and the Citizens
example can also dispatch namespaced extension actions. There is no minigame
ScriptBlocks workspace yet.

The browser uses locally bundled Blockly (see `www/assets/vendor/blockly/UPSTREAM.txt`).
The adapter creates Blockly blocks from each profile’s catalogue and maps
connections to and from the existing rule JSON. It never generates or
executes JavaScript. Disconnected statements and missing sockets prevent saves.

For context-aware external actions and an NPC workspace, see [ScriptBlocks addons](scriptblocks-addons.md).
