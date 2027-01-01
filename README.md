# CultAC

CultAC is an open source Minecraft anticheat designed to support the latest versions of Minecraft.

**This repository is a fork of upstream Grim.** It keeps the GPLv3 Grim 2.0-modern base
(checks, commands, config system, platform SPI) but replaces the PacketEvents dependency
with a custom bytebuffer-based networking pipeline, replaces the 2.0 prediction engine
with the 3.0 simulation engine written by DefineOutside in early 2023, and adds a dedicated Bedrock simulation engine bridged
through Geyser.

This is a modified version of Grim (https://github.com/GrimAnticheat/Grim), changed by CultAC since September 1, 2026.

Discord: https://discord.gg/nyeVp7UFau

## Compatibility


* Java client support: 1.21.2 through 26.4.1
  * Older clients are not supported and are disconnected when they join (observe-only lets them join uninspected)
* Paper 1.21.2, 1.21.11, 26.2, 26.3, or 26.4.
* Velocity; see the [CultAC Companion](paper-companion/README.md) for backend servers behind the Velocity plugin or the
  Geyser extension (Paper, Fabric and Sponge)
* Fabric 26.2, 26.3 or 26.4 dedicated servers, with Fabric API (`fabric-bootstrap/build/libs/CultAC-fabric.jar` in `mods/`)
* Sponge API 20 (SpongeVanilla 26.2 or 26.3; `sponge-bootstrap/build/libs/CultAC-sponge.jar` in `mods/`)
* Any Geyser (Standalone, Spigot, Velocity, Fabric, ...) as a Geyser extension
  (`geyser-bootstrap/build/libs/CultAC-geyser-extension.jar` in Geyser's `extensions/`); it inspects Bedrock players only

Bedrock notes
* GeyserFloatingPoints must be installed as a Geyser addon if players are > 3000 blocks from 0,0
* Cult must be installed on the proxy if using Geyser on the proxy
* On Geyser-Spigot, Geyser-Velocity and Geyser-Fabric, the extension inspects Bedrock players unless the CultAC plugin
  or mod is installed on that same server or proxy: that one then inspects Bedrock players and Java players alike, and
  the extension stays inactive. Java players are inspected only by a CultAC plugin, mod or proxy plugin.
* The extension reaches server-side features (punishment commands, teleports, spectating, validation blocks, ending
  item use) through the [CultAC Companion](paper-companion/README.md) on the server behind Geyser. Set the same
  `bridge.secret` in the extension's CultAC config and the companion's `secret`; without a companion, punishment
  commands only run when Geyser itself has the command.
* Where a CultAC Geyser extension is in front of a server that runs CultAC too, set the same `network.secret` (at least
  16 characters, or the `CULTAC_NETWORK_SECRET` environment variable) on both. The extension then marks the Java
  connections of the Bedrock sessions it inspects and the server leaves them to it instead of inspecting Geyser's Java
  projection a second time. Keep the secret as private as a proxy forwarding secret: a valid mark leaves a connection
  uninspected by the server. Without a secret on both sides, every connection is inspected where it arrives. The mark
  carries its time, so the clocks of the two machines must agree to within 30 seconds.
* This also holds with a Velocity proxy (tested on 4.3.1) between the extension and the servers, and after every
  server switch there. If that proxy runs the CultAC plugin, give it the same `network.secret` too: it then leaves the
  marked Bedrock sessions to the extension, keeps inspecting Java players, and passes the extension's bridge on to the
  server. Without the secret, the proxy inspects Geyser's Java projection of those players and drops the extension's
  bridge.
* That server or mod then also acts as the extension's companion for those sessions: set the same `bridge.secret` in
  both CultAC configs and leave the companion out (it refuses to start next to CultAC). It serves only connections
  that carried a valid mark, and starts when the server starts; a change of either secret needs a restart. A CultAC
  Velocity proxy in between and the companions behind it use that same `bridge.secret`.

## Pull Requests

See [Contributing](CONTRIBUTING.md) for more information about contributing and what our guidelines
are.

## Developer Plugin API

CultAC preserves the published [GrimAPI](https://github.com/GrimAnticheat/GrimAPI)
packages, types, methods, Bukkit services, and events. Plugins compiled against
GrimAPI can keep their dependency on `GrimAC`; CultAC provides that plugin alias.
The implementation lives under `ac.cult.cultac`, while the external API stays under
`ac.grim.grimac.api`.

## Commands and configuration

`/cult` is the primary command. `/cultac`, `/grim`, and `/grimac` are aliases.
Permissions and placeholders use `cult` (for example, `cult.alerts` and `%cult_ping%`).
CultAC loads configuration from `plugins/CultAC/`. When upgrading an existing
installation, move your configuration/data directory from `plugins/GrimAC/` to
`plugins/CultAC/`, update `grim.*` permissions and `%grim_*%` placeholders, and
retain your configured database names and table mappings to keep existing data.
New defaults use CultAC branding. GrimAPI's logical storage IDs and legacy
migration schema names remain unchanged for compatibility.

CultAC can upload captured play to an intake service for analysis. The upload is off until configured;
[Cloud upload](docs/cloud-upload.md) says what it sends, how to configure it and what it costs.

On a Velocity proxy, the companion's `disable-server-checks: true` turns off CultAC's own checks for players on its
server and `disable-cloud-checks: true` keeps them out of the cloud upload; both together also end their simulation.
[Lobby servers](docs/lobby-servers.md) says what stops and what keeps running.

Set `observe-only: true` in `config.yml` to flag and alert without changing gameplay: no kicks of CultAC's own, no
setbacks, no cancelled or rewritten packets, no block or inventory resyncs and no health spoofing. The commands of
`punishments.yml` and cloud bans have a switch of their own, `pause-punishments: true` or `/cult net all punish off`,
and run in observe-only mode too.
Teleports the server sends are left to the server, even when the client ends up elsewhere. A player who
answers no ping within `max-transaction-time` is let go instead of disconnected, and on Velocity a client on
an unsupported version, a Bedrock client without Geyser, or a player whose connection cannot be attached joins
uninspected. The server receives every packet exactly as the client sent it: what a check, crash protection,
movement integrity, `max-clicks-per-tick` or the plugin message limit would cancel, rewrite or drop is still
inspected and flagged, then forwarded unchanged, and a client past `packet-spam-threshold` is logged once
instead of disconnected. `/cult observe <on|off>` (`cult.observe`) writes the key and reloads;
bare `/cult observe` shows the mode. Observe-only still does the following:

* CultAC sends its own pings, bundled with the packets they follow, and withholds the pong that answers one;
* a non-finite rotation from the server is sent as 0, and the player's own pose metadata is stripped;
* the Bedrock movement bridge, including disconnecting a session whose bridge hooks fail;
* while staff `/cult spectate`, their spectator game mode is hidden from the tab list, and staff
  `/cult spectate` and `/cult debug` actions run;
* clicks on CultAC's own menus, such as `/cult label`, are kept from the server;
* on Velocity, client plugin messages on `cultac:bridge` are dropped, and while a bridge secret resolves each
  player's backend connection is greeted on that channel once it reaches play; `bridge.enabled: false` sends
  nothing on it.

## Updating without a restart

Install `bukkit/build/libs/CultAC-paper.jar` on Paper,
`velocity-bootstrap/build/libs/CultAC-velocity.jar` on Velocity, or the Fabric, Sponge or Geyser jar above once to
enable the loader.
The native plugin stays loaded while each anticheat generation runs in its own classloader.

1. Copy a compatible plugin release or runtime jar into the plugin data directory's `updates/` folder
   (`plugins/CultAC/updates/` on Paper, `plugins/cultac/updates/` on Velocity, `config/cultac/updates/` on Fabric
   and Sponge, `extensions/cultac/updates/` on Geyser).
2. Run `/cult update <filename.jar>` with `cult.update` permission.
3. Run `/cult runtimes` with `cult.runtimes` permission to see current and draining generations.

### Numbered builds on Velocity

Three branches publish builds, from most to least proven: `main`, `experimental` and `dev`. Their builds belong to the
channels `stable`, `experimental` and `dev`: main's channel is called stable. Changes land on `dev`, are promoted to
`experimental` as soon as they are approved and their tests pass, and later to `main`, by pull request. Every push to one of them is built as build N and published as the
GitHub release `build-N`, with `cultac-velocity.jar`, `cultac-bukkit.jar`, `cultac-fabric.jar`, `cultac-sponge.jar`,
`cultac-geyser-extension.jar`, the companions (`cultac-companion.jar` for Paper, `cultac-companion-fabric.jar`,
`cultac-companion-sponge.jar`) and a signed `manifest.json`. The manifest and `/cult update <N>` cover the Velocity
jar; install the others by hand. Stable builds are full releases, the newest marked latest; the others are prereleases.
The version reads `0.1.0-b<N>-<channel>-<commit>`. From the proxy console, or with `cult.update` permission:

* `/cult update <N>` installs build N without a restart;
* `/cult update latest [channel]` installs the newest build of a channel, by default the channel of the jar the proxy started from;
* `/cult update builds [channel]` lists the newest builds and marks the running one;
* `/cult update <filename.jar>` still installs a jar from the `updates/` folder.

The loader downloads the manifest and its Ed25519 signature from the release, verifies the signature, then downloads
the jar from the same release, checking its size and sha256, and hot-swaps it. A build that needs another loader
version is refused with "needs a proxy restart"; install its jar and restart. Each install ends in one console line,
such as `b141 → b142 (stable abc1234), 3 players draining`. Players move to the new build on their next server switch or
reconnect.

The installed build number is kept in a state file. On the next start, the loader fetches and verifies that build
before it activates a runtime, for at most 25 seconds, and starts the bundled build after one warning if that fails.
Installing a jar with `/cult update <filename.jar>` forgets the number.

The settings live in the `update` section of the plugin's `config.yml`. `CULTAC_UPDATE_TOKEN` wins over
`update.token` when set and not blank.

| Key | Default |
| --- | --- |
| `update.token` | none; sent only to `api.github.com`, which allows 60 anonymous requests an hour |
| `update.webhook` | none; a Discord-style webhook that receives each install line |
| `update.state-file` | `update-state.json` in the plugin data directory |
| `update.build` | none; the build to start on boot while the state file names none, or `latest` / `latest:<channel>` to start the newest build of the bundled jar's channel, or of `<channel>`, on every boot whatever the state file names; a channel is its branch's name except main's `stable`, a boot never starts a build older than the bundled one, and a `/cult update` install lasts until the next boot (turning follow off later starts the last build it installed) |

```yaml
update:
  webhook: ""
  build: 142
```

## Compiling From Source

Install JDK 25 and Git, and set `JAVA_HOME` to the JDK 25 installation.

1. `git clone https://github.com/CultAC/CultAC.git`
2. `cd` into the cloned directory
3. `./gradlew shadowJar`
4. The final jar is at `bukkit/build/libs/`

Normal builds use the checked-in Bedrock collision catalog. Generator code is maintained
separately; [Geyser's mappings-generator](https://github.com/GeyserMC/mappings-generator) is the public upstream.

## Cult changes from Grim

* Dedicated simulation engine for bedrock players
  * Written and validated to 0.001 accuracy without exemption scenarios
    * Tridents, elytra, slime, honey, water, lava, bubble columns, etc. all match bedrock client
  * Machine generated based upon replaying bedrock packets sequences thousands of times, human validated
  * Listens to bedrock packets directly to increase accuracy
  * Supports client-sided bedrock vehicles such as boats and horses
* Chunk section deduplication. Only one copy per unique chunk section is stored reducing memory usage in common areas.
  * Copy on write on shared chunk sections preserves packet-based blocks, version differences, and latency differences
  * Servers with many players in one area will see a substantial memory decrease
* Bytebuffer based packets rather than PacketEvents
* Lower allocation transaction scheduling
* Lower allocation collision handling
* Fork of Grim 3.0 engine
* Packet driven piston simulation
* FairReach ported from Grim 3.0 to limit latency abuse for reach
* Loss of Spigot support

## Major added checks from 2.0
- Added visibility checks to prevent hitting through walls, placing through walls, and digging through walls
- Added more resilient item use NoSlow checks
- Added a KeepSprint check

## What's not done
* Few additional checks compared to upstream Grim 2.0, the focus is on the bedrock and 3.0 simulation engine
* Extensive bedrock validation
* Some bedrock actions such as riptide aren't perfect, and some feature from the most recent versions of the game aren't implemented
* Reach support for bedrock players. The basis is the same as Java, but Geyser and Bedrock clients change a bunch of small things.
* Validation for non-latest bedrock versions.
* Validation on a variety of bedrock platforms, the primary target was bedrock clients running on Android via Linux
* Validation for bedrock block placing, breaking, interactions etc, especially on touchscreen

## Cult Supremacy

What makes Cult stand out against other anticheats?

### Movement Simulation Engine

* We have a 1:1 replication of the player's possible movements
    * This covers everything from basic walking, swimming, knockback, cobwebs, to bubble columns
    * It even covers riding entities from boats to pigs to striders
* Built upon covering edge cases to confirm accuracy
* The order of collisions depends on the client version and is correct
* Accounts for minor bounding box differences between client versions, for example:
    * Blocks that do not exist in the client's version use ViaVersion's replacement block
    * Block data that cannot be translated to previous versions is replaced correctly
    * All vanilla collision boxes have been implemented
* Bedrock players are simulated by a dedicated Bedrock engine validated against
  vanilla Bedrock client/server behavior, not exempted

### Fully asynchronous and multithreaded design

* All movement checks and the overwhelming majority of listeners run on the Netty thread
* Velocity decodes consumed values with stateless, isolated Via types for the protocol at its physical codecs.
  Java connections use their channel event loop; Bedrock connections use Geyser's tick loop.
* Paper and Velocity share a pinned, isolated ViaVersion/ViaBackwards library for numeric mappings and tag rewrites.
  It uses Via's directed paths and tag handlers without private player connections or exported rewrite tables.
* Vanilla holders keep their bootstrap defaults. Immutable connection snapshots supply tags and item defaults,
  and the isolated placement runtime reads tags from each request without a shared model lock.
* Older Velocity protocols resolve dynamic registry entries by name against the 26.4 defaults, while preserving
  received dimension types.
* The anticheat can scale to many hundreds of players, if not more
* Thread safety is carefully thought out
* The next core allows for this design

### Full world replication

* The anticheat keeps a replica of the world for each player
* The replica is created by listening to chunk data packets, block places, and block changes
* On all versions, chunks are compressed to 16-64 kb per chunk using palettes
* Using this cache, the anticheat can safely access the world state
* Per player, the cache allows for multithreaded design
* Sending players fake blocks with packets is safe and does not lead to falses
* The world is recreated and deduplicated for each player to allow lag compensation
* Client sided blocks cause no issues with packet based blocks. Block glitching does not false the
  anticheat.

### Latency compensation

* World changes are queued until they reach the player
* This means breaking blocks under a player does not false the anticheat
* Everything from flying status to movement speed will be latency compensated

### Inventory compensation

* The player's inventory is tracked to prevent ghost blocks at high latency, and other errors

### Secure by design, not obscurity

* All systems are designed to be highly secure and mathematically impossible to bypass
* For example, the prediction engine knows all possible movements and cannot be bypassed
