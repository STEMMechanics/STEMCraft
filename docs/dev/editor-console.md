# Local rehearsal console

The console is off by default. Set `web-server.editor.console-enabled: true`
to add **Server console** to the editor on the server Mac. The server must bind
to `127.0.0.1` without a public URL.

- `none`: open the console directly, with no login or extra key.
- `code`: sign in to the local editor once; the same session opens the console.
- `link`: use a player editor link. The online player must have
  `stemcraft.editor.console` (granted to operators by default).
- `open` (read-only preview): no console access.

The console accepts Minecraft server commands, not OS shell commands. Keep
`console-enabled: false` on any editor accessible by players on other devices;
this implementation does not expose console access through a public web server.

Routine HTTP requests, including console log refreshes, are quiet by default.
Set `web-server.log-requests: true` to diagnose traffic. Request errors and
console command records are independent of that flag.
