# Lobby servers

On a server without combat, such as a lobby, CultAC on a Velocity proxy can skip work for the players who are there.
The server's own [companion](../paper-companion/README.md) says so, with two settings in
`plugins/CultAC-Companion/config.yml`. Both are off by default and read when that server starts:

| Setting | What it turns off for players on that server |
|---|---|
| `disable-server-checks: true` | CultAC's own checks: their flags, alerts, setbacks and punishments |
| `disable-cloud-checks: true` | The recording and upload for the cloud, so the cloud checks see nothing of them |

The protection against crash and exploit packets stays on with either or both. The moment a player switches to another
server, everything runs again.

The proxy needs no setting: the companion tells it in their handshake, over a channel no client can write to.

Mark only servers where cheating does not matter. A quiet survival, build or parkour server is not a lobby: nobody
there would be checked.

## What saves CPU

- **Both settings on** saves almost everything. The proxy simulates, tracks and records nothing for the players there,
  sends them no pings and forwards most of their packets undecoded.
- **`disable-server-checks` alone saves little while the cloud records the players there.** The cloud's recordings
  contain the results of CultAC's simulation, so the simulation goes on and only what CultAC does with it stops. Where
  the cloud does not record a player, because the upload is not configured or `cloud.uncaptured-servers` names the
  server, this setting alone saves as much as both.
- **`disable-cloud-checks` alone** saves the recording and its upload. CultAC checks the players as on any other server.

## What stops and what stays

With both settings on, or with `disable-server-checks` on a server the cloud does not record:

| Stops | Stays |
|---|---|
| Movement simulation, setbacks and anti-knockback | Checks against crash packets (CrashA, C to I) |
| Every combat, movement, timer, inventory, block and packet-order check | Checks against exploit packets (ExploitA, B, C) |
| Tracking of blocks, entities, inventories and effects | Checks of malformed chat and commands (ChatA, B, D) |
| Latency pings and the timeout for unanswered ones | Client brand, mod and plugin channel detection, BrandSpoofA and B |
| Recording and upload of the player's packets | Findings and staff bans the cloud service sends |
| Hiding other players' health | `/cult` commands, alerts, menus and spectator hiding |

CrashB and ExploitF need tracked state and stop here; with only the server checks off, CrashB stays. ExploitB keeps its
limits on a book's text and leaves out whether the book is held. CrashH drops the longer command suggestions only an
operator may ask for without a flag, as the operator level is not tracked. `incoming-packet-threshold` is not enforced.
The tab list is not tracked either, so a `/cult` command run there may not find a player by the nickname shown there;
their account name always works.

With only `disable-server-checks` on, while the cloud records the player:

- The same checks and CrashB stay, and no other check flags, alerts, sets back or punishes.
- Apart from the packets those checks stop, the server receives what the client sent, and CultAC corrects nothing.
- The simulation, the tracking and the pings go on, as the recordings need them. So do the kicks that are no check: for
  pings left unanswered or answered out of turn. `packet-spam-threshold` counts only the packets the kept checks stop.
- The cloud gets the same recordings as from any other server, without the flags of the checks that are off. Its checks,
  the flags it sends back, the punishments of `punishments.yml` for them and its bans work as on any other server.

With only `disable-cloud-checks` on, nothing but the recording and the upload stops. Findings and staff bans the cloud
service sends for play on other servers still arrive.

## When it starts and ends

- It starts once the companion's handshake is done, for the server checks also once the player's client has answered
  its spawn teleport; usually within a second of joining. Until then the player is checked and recorded, so the cloud
  has a recording of that moment.
- It ends before the player's client leaves the server, so the next server's first packet is already checked and
  recorded.
- Violations earned elsewhere stay with the player.
- A server without a companion or with one that says nothing is checked and recorded in full. A companion that
  disconnects or turns a setting off counts from a player's next switch.
- A player who is there without being recorded stays so until they switch, also when `/cult reload` turns the upload on
  or takes the server off `cloud.uncaptured-servers` meanwhile.
- Bedrock players keep every check and are announced to the cloud as before.

## Versions

- The two settings need a proxy and a companion that know them. A proxy that only knows the older `lobby` setting does
  the same as a new one when both are on, and checks and records everybody when only one is on. A proxy older than that
  ignores all of them.
- `lobby: true`, the older setting, still works and means both, whatever the two settings say.
