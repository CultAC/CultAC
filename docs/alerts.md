# Alert modules and Discord

[Русская инструкция](discord-ru.md)

The punishment group decides **when** to act. A reference such as `"5:5 [TEXT]"` in that group's `commands` list calls the top-level `TEXT` module in [alerts.yml](../common/src/main/resources/alerts/en.yml). Each Discord action chooses one template in [discord.yml](../common/src/main/resources/discord/en.yml). Existing punishment commands and the original Discord configuration still work. Replace the old alert or webhook line if the new module sends the same notification.

## First delivery

1. Add `"5:5 [TEXT]"` under the desired group's `commands` in punishments.yml. This fires at 5, 10, 15 active group flags and so on. An interval of 0 fires once.
2. Set `enabled: true` and `webhook` in discord.yml. The bundled template uses the top-level webhook via the implicit connection `main`. On an existing installation, copy the new sections from the linked example if missing.
3. Run `/cult reload`. Run `/cult testtemplate violation Steve` with a tracked online player to send a preview to the actual channel. Run `/cult alerts test TEXT Steve` to check the whole module. Both require `cult.testwebhook`. Module tests print the planned actions to the caller, skip commands and history writes and send Discord previews with disabled buttons and no pings.

## Modules

Module names are case sensitive. Use letters A–Z, digits, underscores and hyphens. Lowercase built-ins such as `[log]`, `[alert]`, `[proxy]`, `[webhook]`, `[console]`, `[warn]` and `[urgent]` keep their meaning. Unknown module references are skipped. Use `enabled: false` to turn off a module or an action. Each action inherits the module's `cooldown` in milliseconds and can override it. The timer is per player, punishment rule and action. A suppressed repeat is skipped. Optional action conditions are `min-vl` for this check and `max-ping` in ms.

| Type | Settings |
| --- | --- |
| CHAT, ACTIONBAR | MiniMessage `message`, `target` |
| TITLE | `message`, `subtitle`, `ticks`, `target` |
| SOUND | `sound` resource key, `volume`, `pitch`, `target` |
| BOSSBAR | `message`, `color`, `ticks`, `target` |
| CONSOLE, PROXY | `message` for the server log or the existing proxy forwarding path |
| DISCORD | `template` name |
| LOG | Record the flag in Cult history |
| COMMAND | `command` using normal punishment dispatch and immunity checks |
| MODULE | Include the actions of `module` by name. Cycles are rejected. Maximum depth 8, up to 64 actions |

Use `STAFF` (default, respects subscriptions and scope), `PLAYER`, `ALL`, or `PERMISSION` with `permission`. Staff chat uses the existing network alert transport. Other audience effects are local and depend on the platform's Adventure support. Personal actions respect immunity, observe-only and punishment pause. A command is a server console command without a slash. Keep untrusted values such as client brand and verbose text out of commands.

## Templates

Paste the full editor address from [Discohook](https://discohook.org/) or just its Base64 data into `data` with `format: DISCOHOOK`. Edit the bundled link to start with the CultAC example. The plugin decodes it locally. A short link without data is unsupported. Use hosted image URLs. Editor files, endpoints, interactive components and mention settings are excluded. A template can send up to ten messages in order. The last message carries any configured bot buttons.

`format: JSON` accepts a JSON string with a single message, an array, or the editor's messages wrapper. `format: YAML` accepts the message as a mapping directly in the template or under `data`. Use Discord's content and embeds syntax. A single `embed`, quoted hex colors and `timestamp: true` also work. Use `%player%`, `%check%`, `%vl%`, `%uuid%`, `%verbose%`, `%world%`, `%ping%`, `%tps%` and Cult's other placeholders. To ping one role explicitly, set the template's `role-id` and include the Discord role mention in the message content.

## Bot actions

For bot delivery set up a Discord application with a bot, grant access to the destination channel, Send Messages and Embed Links. Keep the application's Interactions Endpoint URL empty for gateway delivery. Set the server process environment variable `CULT_DISCORD_TOKEN` before starting the server. Configure one connection per token and run one instance of the integration per bot. Replace the example snowflakes and merge these sections into discord.yml.

Replace the entire `templates.violation` section with the YAML example below. Remove the old Discohook `data` field because it takes precedence over inline fields.

```yaml
enabled: true
connections:
  staff:
    enabled: true
    type: BOT
    token: "${CULT_DISCORD_TOKEN}"
    guild-id: "111111111111111111"
    channel-id: "222222222222222222"
permissions:
  moderator:
    roles: ["333333333333333333"]
    actions: [profile, acknowledge, kick]
button-actions:
  kick: "kick %player% Unfair advantage"
templates:
  violation:
    connection: staff
    format: YAML
    embed:
      title: "%player% • %check%"
      color: "#5865F2"
      timestamp: true
      fields:
        - {name: "VL", value: "%vl%", inline: true}
        - {name: "Ping", value: "%ping% ms", inline: true}
    buttons:
      - {label: "Details", style: PRIMARY, permission: moderator, action: profile}
      - {label: "Reviewed", style: SUCCESS, permission: moderator, action: acknowledge}
      - {label: "Kick", style: DANGER, permission: moderator, action: kick, confirm: true}
```

The same buttons work with DISCOHOOK and JSON. Buttons require bot delivery. Styles are PRIMARY, SECONDARY, SUCCESS and DANGER. Optional `emoji` accepts Unicode. The permission must allow the action and match a role of the person clicking. The bot checks the server, channel and roles again on confirmation. `profile` shows a private flag summary. `acknowledge` closes the local record. Other action names must map to a fixed console command in `button-actions` using `%player%`, `%uuid%` or `%moderator%` (Discord ID). Commands require confirmation by default. Cult checks the online subject's UUID, name and protection flags before dispatch. A successful dispatch does not guarantee an external punishment plugin applied the sanction.

Cards expire after 15 minutes or on reload. Confirmations last 30 seconds. The bot keeps up to 4096 cards and confirmations per connection. If Discord fails to acknowledge a click, try again. Once the action starts, clicking again shows its status without repeating it, even if Discord failed to display the result.

Each named connection has its own retry queue. Reload clears pending deliveries for named routes. The normal and urgent webhooks share a queue only when they use the same URL. Changing or disabling a URL retires its queue.
