# STEMCraft Citizens editor example

This separate plugin demonstrates an external STEMCraft API module built entirely from shared WebView components. It lists NPCs from Citizens' active registry, which is loaded from Citizens storage (by default, `plugins/Citizens/saves.yml`), groups them by entity type, and opens each NPC in a typed detail view.

The detail view uses a name field, entity type dropdown, and checkboxes for protection, Minecraft AI, flying, nameplate visibility, name holograms, and collision. It also lists the traits registered on that NPC. Saving updates the live Citizens NPC through the Citizens API and calls Citizens' save method so the changes persist to its configured storage. It does not edit YAML text or reload Citizens: the API changes apply to the live NPC immediately.

Build it with `./gradlew :examples:citizens-editor:jar` and install the resulting `STEMCraft-Citizens-Editor` jar alongside STEMCraft and Citizens. The editor is available to users with `citizens.admin`.

## ScriptBlocks add-on

Select a saved NPC and open **ScriptBlocks**. Attach **Make NPC say** to the right-click event, plug in the event’s **NPC** and **Player** chips, enter a short message in the middle, and save. Existing saved message-only blocks still use the NPC and clicking player. Right-click the spawned NPC to see the message privately in your chat. The event provides the real Bukkit player and Citizens NPC; no simulated clicks or server commands are used.

The add-on also registers **Ask the nearest NPC to say** for an item's ordinary use event. It looks for a spawned Citizens NPC within eight blocks and sends a private line of chat if it finds one. The action is absent from repeating held/carried events. Both actions accept a message of up to 160 characters.

The add-on registers ScriptAction instances through STEMCraftAPI.api().rules().scriptBlocks(), asks the service for an applicable action catalogue, and calls workspace(...) for the visual field. It owns its event listener and storage:

- A genuine NPCRightClickEvent supplies player and npc values to citizens:right-click. Cancelled clicks are ignored.
- The workspace includes the shared ScriptBlocks toolbox through sharedCatalogue and sharedReporters. Put shared actions and conditions alongside Citizens actions; the shared runtime validates and runs blocks in order with the clicking player as its target.
- The add-on still owns the NPC right-click event, storage, and permissions. The existing shape of saved NPC scripts is unchanged.
- Citizens persistent metadata stores each validated workspace. Saves require Citizens admin access and the current NPC-script revision.
- Registrations are removed on add-on disable. STEMCraft core never imports Citizens.
- Build with ./gradlew :examples:citizens-editor:jar. Install with a Paper-compatible Citizens build and STEMCraft. To smoke-test persistence, use a throwaway NPC in a local server, save a script, right-click, then restart and repeat.
