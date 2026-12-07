# Item grants

Use `item-grants` in the main `config.yml` or edit grants with `/itemgrants`. The
map key is the permanent grant ID. Existing and new players are eligible; their
saved receipts survive reconnects and restarts. Use a new ID for a new campaign.
Disabling, editing, or deleting a rule does not erase receipts. No rewards are
enabled in the bundled config. A grant with no `enabled` field defaults to true;
an explicit `enabled: false` always wins over dates. The global switch can
disable all grants.

```yaml
item-grants:
  enabled: true
  grants:
    homebound-rollout:
      enabled: false # Enable after registering the charm item.
      worlds: ["survival*"]
      game-modes: [survival]
      triggers: [login, world-entry]
      frequency: once
      if-missing: true
      items: ["stemcraft:homebound_charm"]
    homebound-respawn:
      enabled: false
      worlds: ["survival*"]
      game-modes: [survival]
      triggers: [respawn]
      frequency: every
      if-missing: true
      items: ["stemcraft:homebound_charm"]
    january-2027-login:
      enabled: false
      worlds: ["survival*"]
      triggers: [login, world-entry]
      frequency: daily
      starts: "2027-01-01"
      ends: "2027-01-31"
      selection: random
      items:
        - id: GOLDEN_CARROT
          quantity: 4
        - id: AMETHYST_SHARD
          quantity: "0-3"
        - BREAD
```

- `worlds` is required. Exact names, wildcards such as `survival*` and explicit
  Java regex such as `regex:survival(_the_end|_nether)?` match the entire world
  name. `"*"` matches any world. Default triggers are login and world-entry.
  Entry grants wait 40 ticks (about two seconds), and are skipped if the player
  leaves that world before processing. Respawn grants run the next tick.
- `game-modes` optionally limits grants to the player's actual mode: survival,
  creative, adventure, or spectator. Missing or empty means any mode. The mode
  is checked at delivery time before a reward or receipt, after world/region
  transitions have settled. If a world-entry rule would otherwise apply, it
  waits for an eligible mode during that same visit and runs after the inventory
  switches. Leaving the world, logging out, or reloading clears the pending
  entry. Mode changes do not create new grant attempts, and login-only or
  respawn-only rules do not wait for a later mode change.
- Dates are optional and inclusive, using the server JVM’s time zone. No
  per-grant time-zone setting is used.
- `selection: random` (default) picks one entry; `all` processes every entry.
  An item ID alone means one item. Use a positive quantity or an inclusive
  range, up to 2304 units per entry. A roll of zero gives nothing for that entry.
- `once` attempts once per player; `daily` attempts once per local calendar day;
  `every` attempts on every matching event. When rewards don't all fit in
  ordinary inventory slots, nothing is given. Nothing drops or queues. A
  full-inventory or zero-quantity attempt still counts for once/daily.
- `if-missing` skips each selected item that is already carried. Custom items
  are compared by their item ID. Grants do not change an item's use, recipe,
  or death-drop policy. They run on the server for both Java and Bedrock.

## In-game editing

In game, `/itemgrants list` opens a clickable list and `/itemgrants info <id>`
opens the grant details. Links can open, enable, disable, or prefill edits.
Use Tab to discover actions, grant IDs and values. The same commands work in
the server console without the clickable menus.

These commands require `stemcraft.command.itemgrants` (operator by default).
Edits save to YAML and take effect without a restart. After hand-editing YAML, use
the normal STEMCraft config reload.

```text
/itemgrants list
/itemgrants info january-2027-login
/itemgrants create january-2027-login survival* GOLDEN_CARROT 4
/itemgrants set january-2027-login worlds survival* regex:events_[0-9]+
/itemgrants set january-2027-login triggers login world-entry
/itemgrants set january-2027-login frequency daily
/itemgrants set january-2027-login starts 2027-01-01
/itemgrants set january-2027-login ends 2027-01-31
/itemgrants set january-2027-login selection all
/itemgrants set january-2027-login if-missing false
/itemgrants add-item january-2027-login AMETHYST_SHARD 0-3
/itemgrants set-item january-2027-login 1 BREAD 4
/itemgrants remove-item january-2027-login 2
/itemgrants enable january-2027-login
/itemgrants disable january-2027-login
/itemgrants unset january-2027-login ends
/itemgrants preview january-2027-login PlayerName world-entry
/itemgrants reset january-2027-login PlayerName
/itemgrants global off
/itemgrants delete january-2027-login confirm
```

Create starts disabled. Item numbers come from `info`. Preview checks
eligibility without rolling or giving the reward. Preview and reset use an
online player.

For Homebound grants already in an existing config, run the following after
updating. Changing the filter does not reset receipts or enable a disabled grant.

```text
/itemgrants set homebound-rollout game-modes survival
/itemgrants set homebound-respawn game-modes survival
```
