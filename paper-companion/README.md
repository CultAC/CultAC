# CultAC Companion

A small plugin for backend servers behind the CultAC Velocity proxy plugin or the CultAC Geyser extension: Paper here,
and Fabric and Sponge (see [Fabric and Sponge](#fabric-and-sponge)). It runs no checks. It gives the
proxy the server state and server actions it cannot get from packets, serves the Grim API to plugins on the
backend, and forwards the `/cult` commands to the proxy.

The proxy works without it ("proxy-only" mode); the companion turns on the features listed below for the servers
it is installed on.

## Prerequisites

- The proxy jar (`CultAC-velocity.jar`) is built against the Velocity 3.4.0 API for Java 21, and loads on Velocity
  3.5.1 and 4.2.0.
- The companion is built against Paper 26.3 and runs on Paper 1.21.2 through 26.3, on Java 21 or newer. The Paper
  versions in the [root README](../README.md) apply to the standalone CultAC plugin, not to the companion.
  `./gradlew :paper-companion:checkPaperLinkage -PpaperLinkageServer=<dir>` checks that the jar links against an
  older server; `<dir>` holds the `versions/` and `libraries/` of a Paper paperclip run with
  `-Dpaperclip.patchonly=true`.

## Install

1. Put `CultAC-velocity.jar` on the proxy and `CultAC-companion.jar` on each backend. Do not also install CultAC or
   Grim on the backend; the companion refuses to start next to them. Take both jars from the same release: a proxy
   and a companion that speak different bridge protocol versions refuse to bridge.
2. Use Velocity modern forwarding. The bridge handshake is authenticated in both directions with the forwarding
   secret the proxy and the backends already share; read [Security](#security) before relying on that alone.
   - To use a different secret, set `bridge.secret` in the proxy's CultAC config and `secret` in
     `plugins/CultAC-Companion/config.yml` to the same long random value (at least 32 characters). A companion
     `secret` also works on backends that don't use modern forwarding, and a proxy that doesn't use modern forwarding
     needs `bridge.secret`.
3. Check the logs: the backend prints `Bridge enabled ...; waiting for the CultAC proxy`, and the proxy prints
   `CultAC bridge active on <server>` with the server's capabilities when the first player joins it. A backend
   without the companion is logged once as `No CultAC companion answered on <server>; server-side features stay off
   there until a later join reaches one`.

`debug: true` in the companion config logs the bridge handshake and the bridge messages the backend receives.

## Behind the CultAC Geyser extension

The companion also serves the CultAC Geyser extension, for the Bedrock players that extension inspects. The extension
sits in Geyser (Geyser-Standalone in front of the server, or Geyser-Spigot, Geyser-Fabric or Geyser-Velocity) and
opens one bridge session per Bedrock player each time the server puts that player into a world.

- Set `bridge.secret` in the extension's CultAC config (`extensions/cultac/` in Geyser's folder) and `secret` in the
  companion's config to the same long random value. The extension has no forwarding secret to fall back on.
- A Velocity proxy between the extension and this server passes the bridge through. If that proxy runs the CultAC
  plugin, set the extension's `network.secret` in the proxy's CultAC config as well (see the
  [root README](../README.md)): the proxy then leaves the Bedrock sessions the extension marks to the extension and
  passes their bridge to this server, and keeps its own bridge for the players it inspects. The extension, the proxy
  and this companion then share one bridge secret. Without that `network.secret`, the proxy inspects those players
  itself and drops the extension's bridge.
- A server that runs the CultAC plugin or mod itself needs no companion: with the same `network.secret` and
  `bridge.secret` as the extension, it serves the bridge for the sessions the extension marks as inspected (see the
  [root README](../README.md)), with the server actions listed here but without the Grim API events for those players.
- The Grim API and its flag and command events cover the Bedrock players the extension inspects. `/cult` on the
  backend, Lunar Client mods and the cloud upload's server facts are served to the Velocity plugin only.

## Fabric and Sponge

`fabric-companion/build/libs/CultAC-companion-fabric.jar` (Fabric 26.2, 26.3 or 26.4 with Fabric API, in `mods/`) and
`sponge-companion/build/libs/CultAC-companion-sponge.jar` (Sponge API 20, in `mods/`) are the companion for those
servers. They refuse to start next to the CultAC mod or plugin.

- Their config is `config/cultac-companion/config.properties`, written on first start: set `secret` to the proxy's
  `bridge.secret` or the extension's. They do not read a forwarding mod's secret, so the proxy needs `bridge.secret`
  set too.
- They serve teleports, spectating, game modes, closing inventories, validation blocks, ending item use, console
  commands, world names, TPS, markers and player names. They have no `/cult` command and no Grim API, so the
  features in the table below marked as the backend console's `/cult`, the Grim API and backend plugins cancelling
  events are Paper-only.
- Vanilla worlds have no UUID; each world is named to the proxy by a UUID derived from its dimension.

## Security

- Only the handshake is authenticated; the frames after it are not signed. Their integrity rests on the proxy, which
  drops `cultac:bridge` payloads sent by clients in a network handler right after Velocity decodes them; CultAC's
  packet pipeline strips them too, as a second layer. Every route to a backend running the companion must therefore
  pass through a proxy running CultAC.
- The one exception is a connection that a CultAC Geyser extension marked under the proxy's `network.secret`: its
  `cultac:bridge` payloads come from that extension, not from a client, and the proxy passes them both ways. Whoever
  holds `network.secret` can open such a connection, so keep it as private as the forwarding secret.
- With the forwarding secret, every backend that shares it can bridge. Any plugin on a bridged backend can then run
  CultAC commands as the proxy console (including `/cult reload` and `/cult sendalert`) or as any player connected to
  that backend with that player's proxy permissions, cancel flags and punishments for players on that backend, and
  see the checks and flags of those players. The loader's `/cult update`, `/cult devswap` and `/cult runtimes`, and
  the cloud upload's `/cult cloud`, `/cult findings`, `/cult top`, `/cult label` and `/cult capture`, are refused
  from a backend for every sender. Set a separate `bridge.secret` (step 2) to limit bridging to the
  backends you configure with it. Every backend the proxy connects to receives a handshake it can check guesses
  against offline, so that secret must be long and random; both sides warn when it is shorter than 16 bytes.
- The proxy limits the rate of command, suggestion and alert-toggle messages from each bridged connection, with
  separate budgets for the console and for players. A command over the limit is answered with an error, and an alert
  toggle over the limit is not applied and gets the proxy's current state back.
- Alert, verbose and brand toggles from a backend (the Grim `AlertManager`) turn a setting on only when the player
  holds the matching proxy permission (`cult.alerts`, `cult.verbose`, `cult.brand`); turning one off always applies.

## What the companion adds

| Feature | Proxy only | Proxy + companion |
|---|---|---|
| `/cult spectate` and `/cult stopspectating` (also across servers) | no | yes |
| `/cult debug validationblock` (a real server block) | no | yes |
| Punishment commands that only exist on the backend | no | yes (run on the backend console) |
| `%tps%` in alerts | NaN | the backend's TPS |
| Grim API for plugins on the backend | no | yes (see below) |
| `/cult` from the backend console, RCON and plugins dispatching as the console | no | yes |
| Backend plugins cancelling `FlagEvent` / `CommandExecuteEvent` | no | yes |
| Staff commands find a player by the name the backend gives them | no | yes |
| Diagnostics and `/cult profile` show the context backend plugins set ([Diagnostic context](#diagnostic-context)) | no | yes |

Block, inventory and item-use resyncs and NoSlow run on the proxy from the client's and backend's packets alone, with
or without the companion. With it, a definite NoSlow flag also ends the item use on the backend.

## Cost on the backend

When nothing changes the companion does no per-player work. It sends a message only when a player's world or
diagnostic context changes, plus one server-stats message per second for the whole server. Bridge messages are read
on the Netty thread; only Bukkit actions hop to the main thread.

## Commands

`/cult` (aliases `/cultac`, `/grim`, `/grimac`) is registered on the backend and runs on the proxy. `/gl` is not
available through the companion; use `/cult log <id>`.
Players are normally handled by the proxy before the backend sees the command. The backend console and RCON run
as the proxy console; players run as themselves. Other senders (command blocks, `/execute` entities, plugin
senders) are refused. Console commands need at least one player with an active bridge on that backend, because
the bridge rides player connections. Output arrives after the command returns: once the command is sent, RCON gets
the fixed reply `Sent to the CultAC proxy; the output goes to this server's log`, and the output is written to the
backend log. When it cannot be sent (no bridged player, or too many commands waiting on the proxy), RCON gets the
reason as its reply.

Reloading or re-enabling the companion with players online leaves those players unbridged until they reconnect or
switch servers.

## Grim API on the backend

Plugins that depend on `GrimAC` load against the companion unchanged.

| Works | Notes |
|---|---|
| `getGrimUser`, name, UUID, world, keep-alive ping, `sendMessage`, `hasPermission` | local |
| Brand, client version, transaction ping, sensitivity | mirrored from the proxy; the ping updates when it changes by at least 5 ms and 10% |
| `getChecks` | names, descriptions and settings are mirrored from the proxy; violations start at 0 on each server, take the proxy's value only when a flag reaches a `FlagEvent` listener or a punishment reaches a `CommandExecuteEvent` listener here, and never decay |
| `FlagEvent` (cancellable), `CommandExecuteEvent` (cancellable), `GrimJoinEvent`, `GrimQuitEvent`, `GrimPlayerSetbackEvent`, `GrimTeleportEvent`, `GrimReloadEvent`, legacy Bukkit events | `GrimQuitEvent` runs on the main thread during `PlayerQuitEvent`, or on the Netty thread right after `GrimJoinEvent` returns when the player quits while it runs; the other events run on the Netty thread, `FlagEvent` as on Paper. `GrimJoinEvent` fires when the player's first state and checks arrive, or one second after the bridge is ready, and the player's later events wait for it. The legacy Bukkit events fire in the same order; a legacy quit event raised on the main thread is queued for an async thread and not awaited; `CommandExecuteEvent` covers fewer commands than on Paper (see below) |
| `AlertManager` | toggles apply on the proxy (see [Security](#security)) |
| `reload()`, `reloadAsync()` | run `/cult reload` on the proxy and complete when the proxy has run it, whatever the outcome; listen for `GrimReloadEvent` for the result |
| `getCurrentTick` | the backend's tick |
| `runSafely` | runs on the main thread |

Cancelling a `FlagEvent` stops the violation, alert and punishment that flag would cause. Setbacks do not wait for
the backend: the proxy sets the player back at once, as on Paper, and a cancel cannot undo that setback or a packet
the proxy already dropped inline for that flag. Backend listeners run after every proxy `FlagEvent`
listener and see only the flags no proxy plugin cancelled. A backend that doesn't answer within 100 ms is treated as
not cancelling; after 5 unanswered flags in a row on one connection, cancels stop applying for the rest of that
bridge session (until the player reconnects, switches servers or re-enters configuration). When the first
`FlagEvent` listener registers after startup, the proxy learns about it within one second; flags in that window are
not sent to the backend.

`CommandExecuteEvent` fires only for punishment commands the proxy runs on this backend's console, which are commands
the proxy itself doesn't know. It does not fire for `[alert]`, `[alert:<key>]`, `[log]`, `[webhook]` or `[proxy]` actions, or for
commands a proxy plugin registers; cancel those from a proxy plugin.

Not available through the companion (they throw `UnsupportedOperationException` or are never fired):
`getPacketWorld`, `addRealTimeTask*`, `GrimTransactionSendEvent`, `GrimTransactionReceivedEvent`,
`CompletePredictionEvent`, `GrimVehicleSetbackEvent`.
`registerVariable`/`registerFunction` and `setResyncHandler` are accepted but have no effect, `GrimUser.reload()` does
nothing, and `AbstractCheck.setEnabled` changes only this backend's view of the check. `getLastTransactionSent/Received`
are coarse snapshots. `GrimUser.getFeatureManager()` has no features and ignores `setFeatureState` (it returns
false), `getConfigManager()` returns only the defaults you pass, and storage backends registered through
`getBackendRegistry()` are ignored. Proxy plugins get the full API.

PlaceholderAPI placeholders (`%cult_*%`) are not available on the companion.

## Diagnostic context

Backend plugins can say what a player is doing on the server, such as the mode, scenario or map they play, through
`ac.cult.cultac.companion.api.DiagnosticContext`:

```java
DiagnosticContext.set(player, "mode", "br-solo");     // false when the key or value is rejected
DiagnosticContext.set(player, "map", null);           // removes the key
DiagnosticContext.clear(player);                      // removes every key
```

- Keys match `[a-z][a-z0-9-]{0,15}`, at most 6 per player; setting a seventh key returns false. Values match
  `[A-Za-z0-9._:+-]{1,32}` once each space is replaced with `-`.
- Safe from any thread, and safe to call on join before the proxy link for the player is up: the companion keeps
  the player's whole context and sends it, whole, once the link is ready and again whenever it is re-established.
  A player's changes within one tick reach the proxy as one message; a player who leaves the server loses their
  context.
- The proxy keeps the context while the player stays on this server and starts empty on the next one. It appears in
  `/cult profile` and, as `context k=v ...` with the keys sorted (at most 96 bytes), in the header of the player's
  diagnostics bundles (see [Cloud upload](../docs/cloud-upload.md)).
- A proxy older than the companion ignores the context.
