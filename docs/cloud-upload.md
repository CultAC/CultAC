# Cloud upload

CultAC can stream what it sees of each player's play to an intake service, which analyses it off the server. The
upload is off by default and stays off until you configure it with the address and key your intake service gives you.
This page is for server operators: what leaves the server, how to configure it, and what it costs.

## What is uploaded, and when

While the upload is on, each player's session is streamed from the moment they reach play:

- **Packet captures, in the player's own protocol.** The packets the player's client sent and received, as the
  client's protocol writes them, cut into one frame per client tick. The intake service chooses which packet types it
  wants; CultAC sends only those, never the withheld packets listed below, and strips player-written text from the
  rest. The client's own settings packet is among them: its language, view distance, chat and skin settings and main
  hand.
- **Session facts**, once per session and again after a server switch: the player's UUID, name and client brand, the
  client's protocol version, the server software and version, the target tick length, a few combat-related server
  settings and the player's attack speed, and the names in the damage-type and enchantment registries.
- **Client profile**, when the intake service takes it: what `/cult profile` shows of the player's client (its
  edition, protocol version and release, brand, the client type its brand, plugin channels and mods suggest, mouse
  sensitivity and whether it uses fast math). When the service takes capture extension 1, it also lists the plugin
  channel names the client uses and the mods it reports (each as id, name, version and type), at most 256 names of
  at most 128 bytes each. Sent once known after the session facts, again when it changes, and every few minutes while
  the player stays.
- **Terrain.** The blocks around the player, as CultAC's own world model holds them, so the service can replay
  movement against the same world.
- **Verdicts.** Every tick's check flags, the simulation engine's state and combat geometry (reach targets and
  hitboxes). Flags of packet checks and of the movement prediction carry a short verbose; a movement flag's verbose is
  its offset, the per-axis difference between predicted and reported movement, and the matching prediction and Cult
  Log id where known. A tick carries at most 4 verbose texts, each once per check, and movement flags take at most 2
  of them.
- **The text of a message or command that triggers a chat check, with passwords hidden.** A flag of ChatB, ChatC,
  ChatD or ChatE carries the chat message or command that caused it, so it shows with the flag in the portal. The
  server hides passwords before it sends anything: at the first word that names or may announce a password, login or
  code (`login`, `register`, `reg`, `password`, `code` and the like, in several languages) everything after that word
  is sent as `***`, and so is the word itself when it is not a known name. This goes by known words: a password typed
  without one or before it, or after a server's own command of another name, cannot be recognized. The text is cut to fit 256
  bytes. All other messages and commands stay on the server.
- **Outcomes.** What the server did with the player's inventory clicks, held-slot changes and hand swaps (the item
  keys and counts left in the slots, cursor and hands), and the player's totem pops. Items are named by their key.
- **Other players, as the capture sees them.** The entities around the player, and the tab list's entries for other
  online players: their names, UUIDs, game modes, latency, whether they are listed, and their skin's address on
  Mojang's texture server. Scoreboard teams are kept for their rules and entries, and scoreboard objectives, scores
  and display slots for the sidebar, tab list and name tags they draw, each team and objective under an opaque name
  per stream.
  They are uploaded as the player received them, less the text stripped below. The login packet's list of the
  server's world names is sent as it is.
- **Diagnostics bundles, only on request.** When the intake service asks to watch a player, CultAC keeps a short ring
  of that player's prediction traces (positions, velocities, the nearby block grid, the boxes of nearby entities,
  other players included, the player's name and the world name, under a header with the plugin version, client
  version, brand and ping, the player's game mode, the server software, and the version of any enabled plugin known
  to rewrite movement or packets, such as ViaVersion or ProtocolLib) and uploads a window
  of it when the service asks for one. Nothing is kept or sent for unwatched players. When the service takes capture
  extension 1, a watched player's block updates and forgotten chunks are captured as received, and each chunk the
  player receives or forgets is summarized: its position and, per section, the non-air and fluid block counts and a
  hash of the block states. Staff with `cult.capture` can ask the service to watch a named player for a while with
  `/cult capture` (see [Commands](#commands)).
- **Staff portal roles, only with `cloud.team-sync`.** Off by default. When on, the UUID, name, portal role and
  `cult.portal.*` permissions of players holding any, and of synced players who lost them, are sent to the intake service so
  its portal lists them in your organization. See [Team sync](#team-sync).
- **Your network's bans, only once a network admin turns that on in the panel.** See [Ban reports](#ban-reports).
  While it is off, a server only asks about once a minute whether it is on, naming itself and its ban plugin; it
  reads no ban. Once it is on, the question also carries a hash that tells apart two ban databases.
- **Server settings.** After a network admin enables remote config, servers that allow it report the settings
  available in the portal, each check's alert thresholds and the punishment groups with their kick and ban commands.
  Passwords, keys, tokens and addresses stay local. For other commands in `punishments.yml`, the report only
  indicates that a command exists. See [Settings from the cloud portal](#settings-from-the-cloud-portal).
- **Staff alert settings.** When staff change their alerts, verbose or brand toggle or their alert scope, the new
  value is sent under their UUID and read back when they join, so the choice follows them to every server of your
  organization. See [Staff settings](#staff-settings).

Each connection also announces the plugin's name, version and build commit, whether it runs observe-only or
enforcing, and a SHA-256 hash of the parsed config files with `bridge.secret` and `cloud.api-key` left out. The hash
tells the service that the configuration changed; it does not carry the files' contents or reveal the secrets, and
comments and formatting do not change it. It offers capture extension 1, which the service may take or leave; a
service that does not answer it gets none of what the extension adds.

Java clients are streamed. Bedrock players are announced with their session facts, their client profile and the
reason they are not streamed, and nothing more.

## What is never uploaded

Whatever the service asks for, these packets are never sent. The one text taken from them is that of a message or
command that triggers a chat check, as described above.

- **What the client sends privately.** Chat messages and acknowledgements, commands and command suggestions, its chat
  session key, signs, books, item renames, command-block, structure-block, jigsaw and test-block edits, dialog
  actions, plugin messages (including the client's brand message, though the brand string itself is a session fact)
  and cookie and resource-pack replies.
- **What the server sends that carries chat or text plugins write.** Player, system and disguised chat, chat
  deletions, command completions and the command tree; titles, subtitles and action bars; boss bars; the tab list's
  header and footer; disconnect messages; server data, links and
  report details.
- **Other server packets with data that is not stripped.** Plugin messages, cookie requests and stored cookies,
  transfers to another server, villager trades, map data, tag query answers, advancements, recipes and the recipe
  book's additions, tags, game rules, post-processing effects, waypoints, and debug and test data.
- **Any server or client packet not known here.** A packet CultAC does not know to be free of player text, or to
  strip, is withheld, including those a newer protocol adds.

Player-written text is cut out of the packets that are sent, when CultAC can strip text for the client's version (see
below):

- **Items**, wherever a stack appears (inventories, equipment, entity data, particles, explosions, items inside
  items, and stacks a client sends): names, lore, books, custom, entity and block entity data, and the text inside
  other components. A profile on an item keeps only its skin's address on Mojang's texture server.
- **Entities:** text components and command-block minecart commands, a painting's title and author, a shoulder
  parrot's saved data, and a mannequin's profile but for its skin.
- **Screens and messages:** window titles, death messages, inline dialogs, and a resource pack's prompt and address.
- **The tab list and teams:** display names, chat session keys and their Mojang signatures, profile properties other
  than one unsigned skin, and team display names. A team's name is replaced by an opaque name; its entries, prefix
  and suffix are kept.
- **Scoreboards:** an objective's name is replaced by an opaque name. Its display name, the scores' holders, values
  and displays, and number formats are kept as they came, as a team's prefix and suffix are: they are what the
  sidebar shows. A score update the same as the last one the service received for that holder, and a team update the
  same as the last one it received for that team, are not sent. On a server whose protocol has no text stripping
  codec, objectives, scores and display slots are not sent at all.
- **Block entities** in chunks and block entity updates: their data.

A packet that should be stripped and does not read to its end, or takes more than a fixed amount of work to read, is
not sent. Two things are kept by design: from 1.21.5 on, a client's click carries each component of the clicked
stacks as a 32-bit hash, and those hashes are sent as they are, a name's included; and other players' names and UUIDs
in the tab list.

If the code that strips text cannot load for a client version, CultAC logs a warning once for that version and, until
it restarts, says `textStripped: false` when it connects to the intake; the intake then strips text itself. Packets on
the lists above are still never sent, and without a client version's packet ids none of its packets are. Packets that
would have been stripped go out as they came, text included, but only on a connection that said
`textStripped: false`. Until the intake strips them, they can carry whatever a server or player put in that text,
item data and resource pack addresses included. If stripping stops working on a connection that said
`textStripped: true`, those packets are withheld and the connection reconnects once to say `false`.

The upload has no field for a player's network address. Text it uploads unstripped, on a connection that said
`textStripped: false`, can still contain one, as can strings the client or server provide, such as the client brand,
which are uploaded as they report them.

## Configuration

The `cloud:` block in `plugins/CultAC/config.yml` (`plugins/cultac/config.yml` on Velocity):

| Key | Default | Meaning |
|---|---|---|
| `cloud.url` | `""` | The intake service's address. Must be `https`, or `http` to a loopback host. |
| `cloud.api-key` | `""` | The key your intake service issued. The `CULTAC_CLOUD_API_KEY` environment variable, when set and not blank, wins over it. |
| `cloud.server-id` | `""` | Each upload socket's server id. Empty picks the platform's default, below. |
| `cloud.proxy-id` | `""` | On Velocity, this proxy's name. On Paper, this server's own name. |
| `cloud.uncaptured-servers` | `[]` | Backends whose players are not captured while they are on them, below. |
| `cloud.team-sync` | `false` | Reports staff portal roles to the intake service, below. |
| `cloud.remote-config` | `true` | Allow the network to manage this server from the portal. The network switch starts off. |
| `cloud.remote-config-keep` | `[]` | What this server keeps for itself, below. |
| `cloud.remote-config-commands` | `["*"]` | What punishment groups of the cloud portal may run here besides plain kick and ban commands, below. |

Empty means off: the upload stays off while `url` is empty, or while both `api-key` and `CULTAC_CLOUD_API_KEY` are. It
also stays off, with one warning, while `proxy-id` is empty on Paper, or on Velocity while `server-id` uses `{proxy}`,
and while the key holds anything but visible ASCII characters (a space, line break or invisible character inside it); that warning does not show the key.
The key is checked after surrounding whitespace is stripped, so `" key "` or a key with a pasted trailing line break
is used as `key`. Apply changes with `/cult reload`.

The service names the WebSocket each upload streams to. CultAC uses it only over `wss`, or over plain `ws` when `url`
is `http` to a loopback host and the socket's host is loopback too.

### Server ids

The intake service keeps one stream per server id, so each backend's players arrive under their own id.

- **Velocity:** the default is `{proxy}.{server}`, where `{proxy}` is `proxy-id` and `{server}` is the backend's name
  in `velocity.toml`. Players are uploaded under the backend they are on, and a server switch moves them to the new
  backend's id. A backend's server facts (software, tick length, combat settings) come from the CultAC Companion on
  it, and so do the outcomes of clicks and held-slot changes; without the Companion they are left out. The proxy
  keeps only the combat settings it knows from a Companion and drops anything else a backend sends.
- **Paper:** the default is `{server}`, which is `proxy-id`, the name you give this server. A `/cult reload` that
  changes `proxy-id` names the segments that start after it; players already uploading keep the old name until they
  rejoin.

A dot inside `proxy-id` or a backend's name becomes `-` before it is put in the template, so the template's own dots
are the only ones in an id: `{proxy}.{server}` never gives two proxy and backend pairs the same id. Ids are then
lowercased, characters outside letters, digits, `.`, `_` and `-` become `-`, anything before the first letter or
digit is dropped, and ids are cut at 128 characters. The first time two different names end up as the same id, a
warning names them; give names that differ in letters or digits.

Every writer sharing one API key needs distinct ids:

- Give each proxy its own `proxy-id`. If two writers connect with the same id, the intake service keeps the newer
  one; the older logs a warning and tries again a minute later, so a duplicate `proxy-id` shows as a slow flap.
- Upload from the proxy or from its backends, not both. A backend that uploads on its own while its proxy also uploads
  sends every player twice.

### Backends left uncaptured

`cloud.uncaptured-servers` lists backends, such as lobbies, whose players CultAC does not capture while they are on
them. Each entry is a backend name as `velocity.toml` gives it, matched whole and ignoring case; `*` stands for any
run of characters, so `hub-*` matches `hub-1` and `HUB-EU`. The list is empty by default, which captures every
backend.

```yaml
cloud:
  uncaptured-servers:
    - lobby
    - hub-*
```

- It follows each player: a switch onto a listed backend ends the player's capture there, as any switch does, and
  a switch off it starts a new one at the next backend's login. Each player is decided on their own, by the backend
  they are on.
- While a player is on a listed backend nothing of their play is uploaded, so the intake service holds nothing of
  that time.
- CultAC's own checks, alerts, punishments and flag history run there as everywhere else, and cloud flags and staff
  bans the service sends still reach the player.
- Bedrock players are announced as before.
- A backend can keep its players out itself, with `disable-cloud-checks: true` in its companion's config; see
  [Lobby servers](lobby-servers.md).
- `/cult reload` applies a changed list to players already on a backend: a player on a backend just listed stops
  being captured, and one on a backend just removed starts again, marked as resumed. Where
  the companion turned CultAC's own checks off, it starts again at the player's next switch.
- On Paper the server's own name is `proxy-id`, so the list either matches it and stops the capture on the whole
  server, or does nothing.

### Team sync

With `cloud.team-sync: true`, players holding `cult.portal.viewer`, `cult.portal.moderator` or `cult.portal.admin` are
reported to the intake service, over the upload's own sockets, with the highest role they hold. Each socket offers
team sync at connect; the service answers whether your organization has it on, and says so again whenever that
changes. The service's organization settings decide what a report does: it makes the
player's Minecraft account a member of your organization in the portal with that role, or suggests it for an owner's
approval; an admin role always waits for an owner. The nodes default to false, so operators do not get them
implicitly, but a LuckPerms `*` grants admin.

An owner can also add permissions of the organization's own in the portal, `cult.portal.<name>` with 2 to 32 lower-case
letters, digits or hyphens, and pick the rank each one gives. Adding one needs neither a config change nor a restart.
CultAC then reports every portal permission a player holds. It checks no permission outside `cult.portal.`. They are not
registered on Paper, so give them by name; they default to false like the others, and a LuckPerms `*` grants them all.

- A player still online two minutes after joining who holds a node is reported.
- With LuckPerms, a permission change for that player reports what they hold when it differs, and nothing held once
  every node is gone. When the service sends the accounts it manages, CultAC reports the role LuckPerms stores for those not
  online, at most once an hour. Without LuckPerms these lists are ignored, and the service removes members not
  reported for 30 days.
- Only version-4 (Mojang) UUIDs are reported, at most 100 players in one message every 30 seconds, on one socket the
  service has team sync on for, never from the main thread or a connection's event loop. While no socket has it on,
  nothing is sent and what was queued is dropped; when one turns it on, every checked player online is reported again.
- It needs the upload configured: nothing is sent while the upload is off (`url`, `api-key` or a required `proxy-id`
  missing), or while no player keeps a socket open. Observe-only does not change it. Turning `cloud.team-sync` on or
  off and running `/cult reload` reconnects the sockets.

On Velocity the online check asks the proxy's permission provider (LuckPerms-Velocity answers it), and the LuckPerms
change listener and offline sweep run when LuckPerms is installed on the proxy. On Paper they use Paper's permissions
and LuckPerms the same way.

### Settings from the cloud portal

An admin or owner can turn on **Remote config** in **Manage → Config**. It starts off for each network.
Until then, connected servers check for activation without sending their settings. Existing networks start with
their local settings. New networks with unmodified files may start on the default, which includes automatic bans.

Connected servers check every five seconds. Switching off restores local files and keeps the settings saved in the
portal. Neither panel action needs a restart. An offline server learns about a change when it reconnects.

To exclude one server, set the following under `cloud` and run `/cult reload` on that server.

```yaml
cloud:
  remote-config: false
```

- An explicit `false` always wins, including one written by a previous build. Set it to `true` and run
  `/cult reload` once to allow panel control again.
- The files on disk stay as they are. What the portal sets counts in their place until it is taken back there.
- A config with a value that is not allowed, or that the server cannot load, changes nothing: the server keeps what it
  ran before, and the portal says why.
- The last config is saved in `cloud-config.json` in CultAC's folder and runs from the start, also while the cloud
  cannot be reached.
- Players keep their flags in every punishment group a change leaves as it is. `/cult reload` starts the counts over,
  as always.
- Passwords, keys, tokens, addresses, the database and the network connection are never set from the portal.

With it on, the server still has the last word:

```yaml
cloud:
  remote-config: true
  remote-config-keep:
    - Simulation          # every setting under Simulation
    - prefix              # one setting
    - on:Timer            # whether this check runs
    - punishments         # the whole punishments.yml
  remote-config-commands: ["*"]
```

- `remote-config-keep` names what the portal never changes here.
- `remote-config-commands` are the commands the portal may run besides `kick`, `ban`, `tempban` and `banraw` with the
  flagged player right after them: in a punishment group, as its kick or ban command and for staff bans. `["*"]` allows
  every command but the ones that control the server or its permissions, such as `stop`, `op` and `lp`. Name their first
  words to allow only those, such as `[warn, jail]`, and `[]` allows none.
- The commands of this server's own `punishments.yml` are shown in the portal to the people who may edit the config there,
  also ones that hold a password or an address with a token. The portal may always run them as they are written here.
- Checks on or off, punishments, observe-only mode and whether the server checks players can be switched by staff too:
  with a [network command](network.md), `/cult observe` or in `config.yml`. The newest change counts. What staff switched
  stays as they set it until somebody sets that switch to something else in the portal, which names what a server keeps.

### Staff settings

While the upload is configured (`url` and `api-key`), each staff member's alert toggles (`alerts`, `verbose`,
`brands`) and alert scope (`alert-scope`: `server` or `global`) are kept by the cloud for your organization as well as
in this server's datastore. A change is sent when staff make it. At join, staff holding `cult.alerts`, `cult.verbose`
or `cult.brand` first get this server's values, then the cloud's once they arrive; a toggle applies only with its
permission. Staff who never chose a scope keep `alerts.default-scope`, which is never stored. When the cloud cannot
be reached, this server's values stay. Without the upload only the datastore keeps them.

### Staff bans

Staff can ban a player from the cloud panel. The cloud service holds the ban until one of your organization's
servers claims it and runs it with that server's own command. Each ban runs once, on the one server that claims it, so
set the commands where your ban plugin runs (on the proxy, or on every backend when each backend runs it against a
shared database) and leave them empty everywhere else.

| Key | Default | Meaning |
|---|---|---|
| `cloud.staff-ban.command` | `""` | Runs every ban when it holds `%duration%`; otherwise permanent bans and bans whose length your server decides. |
| `cloud.staff-ban.temp-command` | `""` | Optional. Runs timed bans in place of `command` when it holds `%duration%` or `%seconds%`. |

The panel's ban policy decides what staff fill in, and so which kind of ban reaches your server and which command
runs it:

| Ban | Command |
|---|---|
| Timed: staff picked a length | `temp-command` when it holds `%duration%` or `%seconds%`; else `command` when it does; else this server never takes it |
| Permanent | `command`; else `temp-command` when it holds `%duration%`, which runs it only when the ban policy sets a permanent length such as `perm` (else the ban is not run); else this server never takes it |
| Length set by your server: the policy asks staff for no length | `command`; else `temp-command` when it holds neither `%duration%` nor `%seconds%`; else this server never takes it |

A command without a length therefore never turns a timed ban into a permanent one. When your ban plugin decides every
length, let the ban policy ask staff for none. A permanent ban never runs as a `temp-command` missing its length. One `command` such as
`ban %silent% %uuid% %duration% %reason%` covers every ban for a ban plugin that reads a ban without a length as
permanent.

| Placeholder | Value |
|---|---|
| `%player%` | The name, or the UUID when it is unknown, starts with `-` or has characters other than letters, digits, `_`, `.`, `*` and `-`. |
| `%uuid%` | The player's UUID. |
| `%reason%` | The reason your server gets: the picked reason's value (else its label), the text staff typed, or empty when the policy asks for no reason. |
| `%reason_label%` | The reason as staff saw it: the picked reason's label, or the text staff typed. |
| `%cheat%`, `%cheat_id%` | The cheat's display name and id; empty for a ban for something other than a cheat. |
| `%duration%` | A timed ban's length: `30m`, `12h`, `7d` (the largest of days, hours and minutes that divides it, else seconds as `90s`). A permanent ban's is the value the ban policy sends for Permanent: empty by default, or a word such as `perm`. Empty when your server decides the length. |
| `%seconds%` | A timed ban's length in seconds; empty for other bans. |
| `%silent%` | The ban policy's silent flag, such as `-s`, when staff ticked Silent; else empty. |
| `%staff%` | The banning staff member's name on the panel. |
| `%staff_uuid%` | The banning staff member's Minecraft UUID when the panel knows it; else empty. |
| `%ban_id%` | The panel's id for the ban. |
| `%link%` | The player's page on the cloud panel. |
| `%evidence%` | A link to the evidence the ban rests on, such as a replay; else empty. |

How a command is filled:

- Control characters and line breaks are removed from every value and its whitespace collapsed; `%reason%`,
  `%reason_label%` and `%staff%` keep at most 200 characters. `%link%` and `%evidence%` keep only letters, digits and
  `:/?=&.%_-~`, and are empty unless they then start with `https://` or `http://`; `%staff_uuid%` is empty unless it is
  a dashed UUID.
- A word of the command (the text between two spaces) holding a placeholder that fills empty is left out whole, so
  `--sender=%staff_uuid%` disappears rather than leaving `--sender=`, and an empty `%silent%` or `%duration%` leaves no
  gap. The words left are joined with single spaces.
- `%reason%`, `%reason_label%`, `%staff%` and `%cheat%` may hold spaces, so they are only safe at the end of the
  command: put `%reason%` last, after `%duration%`. A ban plugin may also read a reason such as `1d spam` as a length.
- Text other than `%reason%` and `%reason_label%` never contains `=`, so it cannot read as a key in a `key=value`
  command, and a value that would start with `-` gets a leading `'` (within the 200 characters). In a command holding
  `=%` (a `key=value` command), a ban whose `%reason%` or `%reason_label%` holds a word starting `name=` is not run.
- A value never adds a flag to the command: a ban whose value holds a word starting with `-` anywhere else is not run,
  and `%silent%` must be one word starting with `-`. Only the placeholders the command uses are checked.
- A placeholder CultAC does not know stays as it is, and a leading `/` is dropped.

Examples, to check against your ban plugin's own documentation:

| Ban plugin | `command` | `temp-command` |
|---|---|---|
| LiteBans | `ban %silent% %uuid% %duration% %reason%` | empty |
| LibertyBans | `ban %silent% %uuid% %duration% %reason%` | empty |
| AdvancedBan | `ban %silent% %player% %reason%` | `tempban %silent% %player% %duration% %reason%` |
| BanManager | `ban %silent% %player% %reason%` | `tempban %silent% %player% %duration% %reason%` |
| EssentialsX | `ban %player% %reason%` | `tempban %player% %duration% %reason%` |
| Vanilla | `minecraft:ban %player% %reason%` | empty: vanilla has no timed ban, so this server never takes timed bans |

BanManager needs a reason, so ask staff for one in the ban policy. The command runs as console, so the ban plugin
records Console; to keep the moderator's name, add `%staff%` to the reason, as in `ban %player% %reason% (by %staff%)`.

On a Paper server, write the ban plugin's namespaced command: its name in lower case, a colon, then the command, such
as `litebans:ban`. A bare `ban` runs vanilla `minecraft:ban` on a server where the plugin is missing, for example a
backend of a network whose ban plugin runs on the proxy, and bans the player on that one server only; the namespaced
command reports `unknown command` there instead.

While the upload is configured and either command is set, CultAC asks the service for the pending bans its commands
can run (timed, permanent, or of a length your server decides) every 10 seconds, or as often as the service says (5 to
60 seconds). A server where the player is online claims the ban at once. The others wait 15 seconds, or the service's
grace, and as long as the network messaging lists the player on another server or proxy, so the player's own server
takes it. The claimed ban runs as console on the main thread (on Velocity from the proxy console; when the proxy has no
such command, on a backend through the CultAC Companion), and the outcome goes back to the service. The player may be
offline: the command must take a player who is not on the server, as ban plugins do. While the player is on the proxy,
only the backend they are on is asked; without the companion or the command there, the ban waits until they move or
leave. With the player gone, the proxy asks the backend they were last on, then the one that last ran the command, then
the others, the one with the most players first, until one has the command. It reaches a backend only through a player
on it, so a proxy without players on such a backend leaves the ban to the others. A ban nothing ran goes back to the
service, which hands it out again for a while. The results:

| Result | Meaning |
|---|---|
| `dispatched` | The server or proxy found the command and ran it. |
| `ran on <backend>` | That backend ran the command. |
| `did not run on <backend>, …` | None of these backends knows the command. |
| `could not reach <backend>` | The connection to it closed before the command was sent. |
| `sent to <backend>, no answer` | The command went to that backend, which did not answer within 2 seconds or whose command threw; it may have run there, so no other server gets it. |
| `the server they are on takes no commands now` | The player is on a backend without the companion, or is joining one; the ban waits. |
| `unknown command` | The server or proxy has no such command. |
| `not run: the server was busy` | The main thread did not take the command within 30 seconds; it never runs later. |
| `not run: no command here runs timed bans: …` | Neither command can run this kind of ban (see the table above); the same for permanent bans. |
| `not run: permanent bans need cloud.staff-ban.command, or a permanent length set in the ban policy` | Only `temp-command` runs permanent bans here and the ban policy sets no permanent length, so `%duration%` would fill empty; the command did not run. |
| `not run: %reason% has a flag word (- and a letter)` | That placeholder would have added a flag to the command, which did not run. |
| `not run: %reason% has a name= word, which this key=value command would read as an option` | The same for a key in a `key=value` command. |
| `not run: %silent% is not one flag starting with -` | The silent flag is not one word starting with `-`; the command did not run. |
| `not run: the command is empty once filled` | Every word of the command filled empty; nothing ran. |
| anything else | The error the command threw. |

When the service cannot be reached to take a result, CultAC retries every 10 seconds until it can, also across
`/cult reload`; a result the service refuses (for example a revoked key) is not sent again. A claimed ban not yet run when `/cult reload` happens is not run; the service offers it again once its
claim lapses. Staff bans are not punishments: `punishments.yml` and observe-only do not apply to them. A server never
runs the same ban twice, and a server without the matching command never claims one, so leave both empty on servers
that should not ban. `/cult reload` applies changes.

### Cloud bans

Gladiator can ban cheaters by itself. Under Cloud bans in the portal your network picks a level for each group of cloud
checks; every group is off until then. Each ban reaches the server its player is online on and runs your ban command:
the Ban command of the portal's punishment groups, else the first ban command in `punishments.yml`, else
`ban %player% Cheating`. Reason and length are what that command says. It takes the placeholders of a punishment
command; `%check_name%` and `%group_flags%` name the group of cloud checks and never a check in it. Nothing else has to
be set: no group of `punishments.yml` and no switch of a cloud flag. A cloud ban is no flag: it counts no violation,
runs no group of `punishments.yml` and is not in `/cult history`.

Once the command ran, staff with alerts on get one line, `FrostyOtter was banned for Aim and Triggerbot`,
the console gets one with the command that ran, and the webhook of `discord.yml` gets one message with
links to the replay and the player page. If the command fails, all three say that instead, and the console
and Discord say why. They name the group and never its checks, and the player is told
neither. The texts are `cloud-ban`, `cloud-ban-failed`,
`cloud-ban-withheld` and `cloud-ban-hover` in `messages.yml` and `ban-title`, `ban-content`, `ban-failed-title` and
`ban-failed-content` in `discord.yml`; a file without them uses the shipped ones.

- It never runs while punishments are off, for a player with `cult.immune`, or for one exempt from the check or marked
  clean in the portal. Observe-only mode does not stop it. The service then gets `not banned: ` and why, and in the
  first two cases staff get a line that the player would have been banned.
- A player who left is banned too, a minute after they left, by the server they were last on. It goes by what they
  were when they left: `cult.immune` and the checks they were exempt from. A server that knows nothing of them any more,
  as after an update of CultAC, leaves the ban until they next join, within 24 hours. So does one whose Ban command has a
  placeholder that needs the player, such as `%brand%`.
- A server that can't run the portal's Ban command gets none of these bans. The portal then says why the group is not
  active.
- A network that had cloud flags on before cloud bans came keeps banning through `punishments.yml` until it switches in
  the portal.

### Ban reports

Your network's own bans can show in the cloud panel: whether a player is banned, until when, why and by whom. A network
admin turns this on in the panel, under Connect; it is off until then, and there is nothing to set in CultAC. While it
is on, a server reads its ban plugin about once a minute and sends the player's UUID and, where the plugin gives it,
name, the ban's start, end, reason, staff member and server, and an unban's time, staff member and reason where the
plugin keeps them. A report is information for your staff: it never bans or unbans anyone.

| Ban plugin | Read on | What is sent |
|---|---|---|
| LiteBans | the server or proxy it runs on | Running bans, those of the last 12 months, and who lifted a ban and why |
| LibertyBans | the server or proxy it runs on | Running bans and when one is lifted |
| AdvancedBan | the server it runs on | Running bans and when one is lifted. On a server behind a proxy AdvancedBan stores names alone, so only bans of players that server has seen lately are sent |
| EssentialsX, or the server's own `/ban` | the server | Running bans and when one is lifted, as bans on that server alone |

The first one found in that order is read. Bans of an IP address alone are never sent. Servers that share one ban
database are recognized, and one of them reads it. The players last reported as banned are kept in
`reported-bans-<plugin>.json` in CultAC's folder, so an unban while the server was down is still seen. LiteBans
keeps its lifted bans itself; only a ban deleted from its database while the server was down is missed. `/cult cloud`
says when bans are reported.

With another ban plugin, send each ban to the service's web request yourself; the panel's Connect page shows how.

### Cloud flags

Cloud flags are broad categories the cloud service flags a player under. Each is off until your organization turns it
on in the Gladiator panel. Every flag has a check of the same name:

| Check | Category |
|---|---|
| `CloudCombat`, `CloudCombatExperimental` | Combat |
| `CloudAutomation`, `CloudAutomationExperimental` | Automation |
| `CloudClient`, `CloudClientExperimental` | Client |
| `CloudExploit`, `CloudExploitExperimental` | Exploit |

While the upload is configured, a flag reaches the server while the player is online on it, and raises one violation
of that check. A flag for a player who is offline waits until they are online on one of your organization's servers.
These checks only flag: they never set back or cancel anything. What a flag does is up to `punishments.yml`. A flag
that comes with a ban of the service ([Cloud bans](#cloud-bans)) reaches no group here. The
default `Cloud` group selects them along with `Cloud` and bans nothing; to ban on the stable flags, add a group such
as:

```yaml
CloudFlags:
  remove-violations-after: 86400
  checks:
    - "CloudCombat"
    - "CloudAutomation"
    - "CloudClient"
    - "CloudExploit"
    - "!Experimental"
  commands:
    - "1:0 [alert]"
    - "1:0 [webhook]"
    - "1:0 ban %player% Unfair advantage"
```

Selectors match check names as case-insensitive substrings, so `CloudCombat` alone also selects
`CloudCombatExperimental`. A `!` entry removes every check whose name contains it, wherever it stands in the list, so
`"!Experimental"` keeps the group to the stable flags.

`[alert:alerts-format-suspected]` alerts staff that the player is suspected of cheating. Its `%categories%` in
`messages.yml` names what the service suspects them of, such as ` (Triggerbot, AimAssist)`: the flag's own category
first, at most four, the rest on hover. It is empty when the service names none.

## Commands

| Command | Permission | What it does |
|---|---|---|
| `/cult cloud` | `cult.cloud` | The upload's state: on or off and why, each socket's queue and counters, held frames, and the diagnostics watches. |
| `/cult findings <player> [count]` | `cult.cloud.view` | The player's latest findings from the intake service, newest first; 15 unless `count` (1 to 200) says otherwise. |
| `/cult top [check] [minutes]` | `cult.cloud.view` | The 10 players with the most confident findings over the last 30 minutes, or `minutes` (up to 7 days), for one check or all. |
| `/cult label <player> <cheat> <high\|extreme> <24h\|3d\|7d\|30d> [note]` | `cult.cloud.label` | Labels the player as using one cheat over that span, ending now. |
| `/cult label <player> clean <high\|extreme> [note]` | `cult.cloud.label` | Labels the player clean across every check, with no span: their stored play and all play from now on, until revoked. |
| `/cult label list <player>` | `cult.cloud.label` | The player's labels. |
| `/cult label revoke <id> [reason]` | `cult.cloud.label` | Revokes a label. |
| `/cult label <player>` | `cult.cloud.label` | On Paper, for a Java player: the label menu, a dialog for the verdict (Cheating, Suspected, or Clean with `cult.cloud.label.clean`), the checks, the confidence and a 1 to 30 day span (each staff member's last span is remembered), then a review with each check's flags over the span and any clashing label on file. Confirm closes the menu and one chat line says what was labelled. Bedrock players are pointed at the commands above. |
| `/cult capture <player> [duration] [reason]` | `cult.capture` | Asks the intake service to capture the player for diagnostics for 1 to 60 minutes (10 unless `duration` says otherwise, as `30`, `30m` or `1h`), as if it had asked to watch them. The answer says how often the service cuts a bundle besides those on flags, and how many captures your organization has live. |
| `/cult capture list` | `cult.capture` | Your organization's live captures: player, time left, who asked and why. |
| `/cult capture stop <player>` | `cult.capture` | Ends the player's capture. |

On Paper these permissions default to operators. Behind Velocity these commands run only on the proxy, from its
console or from a player in game: the proxy refuses them when a backend forwards them, whoever it names as the sender.

Findings come from the intake service while the upload is configured and are kept in memory: 200 per player and
20,000 in all, for up to 30 minutes after the player leaves. Past 20,000 the findings of the player gone longest go
first. Each socket's findings are taken only for players uploaded on that socket, or who left it within those 30
minutes and are among the last 4,096 to leave it; others are dropped, so a late finding can be lost. Labels go to the
service's label API with the server's API key, naming the labelling player's UUID; the service takes them only from a
moderator (or above) of the key's organization with that Minecraft account on their profile, so the console can only
list. The cheats a label may name, their order and their display names come from the cloud service, fetched when the
upload is configured and every 30 minutes after; until it answers, or when it does not, the list shipped in the plugin
is used. Cheats the service no longer offers still show their names on stored labels but cannot be labelled anew.
`/cult label list` shows the first 50 labels. Players are named by UUID, online name or a Mojang lookup (at most
8 at once, each name remembered for 10 minutes), so `/cult findings` and `/cult label` refuse on an offline-mode
server that has no online-mode proxy in front. The service calls run off the calling thread, and the service's text is
shown on one line.

`/cult capture` sends the service the player's UUID, the minutes, the reason (at most 200 characters) and the name of
the staff member or console that asked, with the server's API key. The service answers 403 when the key may not
request captures or diagnostics are off for the organization. It answers 409 when there are too many live captures:
with the organization's live captures listed when the organization already has as many as it may, or with the error
`global-limit` when the service as a whole does, in which case a later try can succeed. The answers staff see are the
`capture-*` messages in the messages file.

## When the upload turns itself off

CultAC speaks intake protocol 5 only, and offers nothing else.

- **422 from the intake service.** The service does not accept protocol 5. The upload turns off for the whole server
  with one warning naming the offered protocol, and stays off until `/cult reload` or a restart.
- **Another protocol agreed.** If the service answers the connect with any protocol but 5, or none, CultAC streams
  nothing, warns once ("The cloud did not agree intake protocol 5; not streaming") and asks again with backoff.
- **zstd missing.** The runtime jar bundles zstd for Linux (x86-64 and ARM64), Windows (x86-64) and macOS (Intel and
  Apple silicon). Where it cannot load, on Paper and Velocity alike, the upload stays off with one warning, since
  protocol 5 is zstd-compressed.
- **Other errors** (the service unreachable, a refused or dropped connection) retry with backoff, from 1 up to 30
  seconds apart. Play during the outage is not uploaded; each player's stream starts again once the connection is
  back.

## Cost

- **While off:** nothing. With `cloud.url`, `cloud.api-key` and `CULTAC_CLOUD_API_KEY` all empty, CultAC loads none
  of the upload's code, registers no listener and keeps nothing per player. Behind Velocity, each backend's Companion still sends its server
  facts once when a player's bridge session becomes ready, and that player's combat settings then and whenever a
  once-a-second check on its main thread finds them changed; with the upload off the proxy keeps nothing of them.
- **Bandwidth:** each streamed player's packets and terrain, compressed with zstd, and a burst of terrain at each
  session start. Combat, busy inventories, a larger terrain radius and diagnostics cost more.
- **CPU:** the capture runs on each player's network thread and compression on a small shared pool (a quarter of the
  cores, 2 to 4 threads). The main thread does one facts read per join on Paper.
- **Memory:** a few KB per online player (a frame of more than 256 packets holds more until it is sent), and at most
  16 diagnostics cuts, one capture policy and, between two cuts, one watch stop and start from the service waiting for
  a player's network thread; further cuts are dropped and counted. Up to 128 MiB of queued uploads per server process,
  and up to 64 MiB more of capture frames not yet queued, shared by every player and at most 16 MiB of it for one
  player. While `/cult update` drains the old runtime, each runtime has its own budgets. When the service falls
  behind, or a budget is full, frames are dropped and counted, not buffered without bound.
- **Diagnostics:** only watched players pay, and only they have block updates captured and chunks summarized. A watch whose capture gets slower than 1 ms at the 99th percentile ends
  on its own.
