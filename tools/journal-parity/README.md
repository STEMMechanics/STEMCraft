# Disposable world-journal comparison fixtures

These manual JavaPlugin sources reproduce reference cases described in
[the parity checklist](../../docs/World-Journal-Parity.md). They are excluded
from the plugin source sets and are not production plugins.

- Use Java 25 and Paper 26.3 build 273. Use CoreProtect CE 25.0 with its
  default logging and API enabled for reference runs.
- Each source is one fixture. Compile with Paper API and the relevant
  plugin/API classes, then package the compiled fixture class and a
  `plugin.yml` with `main` set to the source class, `version: 1` and
  `api-version: '26.3'`. CoreProtect fixtures also need
  `depend: [CoreProtect]` and CoreProtect's release jar present.
- The STEMCraft piston and flood fixtures uses isolated SQLite in memory and supplies
  the journal with the real Paper event/scheduler bridge from the test
  harness. Include STEMCraft API and journal classes, plus SQLite JDBC, in
  that fixture's jar. It invokes the audit command dispatch and the actual
  rollback writer; it does not depend on CoreProtect.
- Start only on loopback, in a disposable world with no production data.
  Each fixture places blocks and may perform a real rollback in that world.
  Capture the fixture markers and final block states from the server log.
- The CoreProtect piston fixture can be repeated with
  `-Dstem.parity.keep-piston-powered=true`. The flood fixture constructs a
  bucket event for a test actor before running native water ticks; it is not
  a test of a real logged-in client or pickup attribution.
