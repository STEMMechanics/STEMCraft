# Item grants

Use `item-grants` in the main `config.yml` to grant vanilla or registered custom items.
The map key is the permanent grant ID. The plugin keeps receipts on each player's
saved data, so both existing and new players are eligible, and reconnects and
server restarts do not reset an award. Use a new ID for a new campaign; toggling
the old ID off and on does not reset the receipts. No grants are enabled by
default. Use the normal STEMCraft config reload to apply edits.

```yaml
item-grants:
  enabled: true
  grants:
    homebound-rollout:
      enabled: false # Enable after registering the charm item.
      worlds: [survival]
      triggers: [login, world-entry]
      frequency: once
      if-missing: true
      items: ["stemcraft:homebound_charm"]
    homebound-respawn:
      enabled: false # Enable after registering the charm item.
      worlds: [survival]
      triggers: [respawn]
      frequency: every
      if-missing: true
      items: ["stemcraft:homebound_charm"]
    january-2027-login:
      enabled: false # Example only.
      worlds: [survival]
      triggers: [login]
      frequency: daily
      timezone: Australia/Brisbane
      starts: "2027-01-01"
      ends: "2027-01-31"
      items: [GOLDEN_CARROT, BREAD, AMETHYST_SHARD]
```

- `worlds` is required; `["*"]` means any world. Default triggers are login and world-entry.
- With multiple item IDs, each eligible grant selects one with equal probability and gives one copy.
- Dates are optional and inclusive, using the configured time zone (UTC by default).
- `once` attempts the grant once per player; `daily` once per local calendar day;
  `every` on every matching event. A full inventory skips the reward, with no
  item dropped or queued. A skipped once/daily attempt still counts for that period.
- `if-missing` skips a selected item already carried by the player. It compares
  custom IDs, not display names or just the vanilla backing material.
- Grants are independent of an item's use, crafting rules, economy and death drops.
  They work through server events, not Java or Bedrock inventory-window events.
