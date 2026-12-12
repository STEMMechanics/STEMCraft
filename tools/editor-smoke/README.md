# Item editor smoke test

With Playwright available to Node and Chromium installed, run:

```sh
node tools/editor-smoke/item-drafts.cjs
```

Set `CHROMIUM_EXECUTABLE` to use an existing Chromium binary. The test runs the
real editor assets and Blockly against a local fixture; it does not edit items
on a Minecraft server. It checks browser-tab recovery, canvas and sticky-note
positions, an in-place save, the next save's revision, and conflict handling.
