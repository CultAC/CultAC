# Lobby servers

On a server without combat, such as a lobby, CultAC on a Velocity proxy can skip its work for the players who are
there. It then simulates, checks and records nothing for them, sends them no pings and forwards most of their packets
undecoded. The moment they switch to another server, every check runs again.

It is off by default. Set `lobby: true` in `plugins/CultAC-Companion/config.yml` of the lobby server's
[companion](../paper-companion/README.md) and restart that server. The proxy needs no setting: the companion says so in
its handshake with the proxy, over a channel no client can write to.

Mark only servers where cheating does not matter. A quiet survival, build or parkour server is not a lobby: nobody
there would be checked.

## What runs in a lobby

| Stops | Stays |
|---|---|
| Movement simulation, setbacks and anti-knockback | Checks against crash packets (CrashA, C to I) |
| Every combat, movement, timer, inventory, block and packet-order check | Checks against exploit packets (ExploitA, B, C) |
| Tracking of blocks, entities, inventories and effects | Checks of malformed chat and commands (ChatA, B, D) |
| Latency pings and the timeout for unanswered ones | Client brand, mod and plugin channel detection, BrandSpoofA and B |
| Recording and upload of the player's packets | Findings and staff bans the cloud service sends |
| Hiding other players' health | `/cult` commands, alerts, menus and spectator hiding |

CrashB and ExploitF need tracked state and stop with the rest. ExploitB keeps its limits on a book's text and leaves out
whether the book is held. CrashH drops the longer command suggestions only an operator may ask for without a flag, as
the operator level is not tracked. `incoming-packet-threshold` is not enforced. The tab list is not tracked either, so a `/cult` command run in a
lobby may not find a player by the nickname shown there; their account name always works.

## When it starts and ends

- It starts once the companion's handshake is done and the player's client has answered its spawn teleport, usually
  within a second of joining. Until then the player is checked.
- It ends before the player's client leaves the server, so the next server's first packet is already checked.
- Violations earned elsewhere stay with the player.
- A server without a companion, with an older one or with one that says nothing is checked in full. A companion that
  disconnects or turns `lobby` off counts from a player's next switch.
- A proxy older than this setting ignores it and checks everybody.
- Bedrock players keep every check and are announced to the cloud as before.
