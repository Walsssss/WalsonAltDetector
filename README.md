# WalsonAltDetector

**WalsonAltDetector** is a Paper server plugin that records Minecraft usernames, IP addresses, and login history to help staff investigate possible alternate accounts. It can enrich recorded IP addresses with geolocation and VPN/Tor indicators, notify staff in-game, and send interactive alerts to Discord.

- **Developer:** Walson
- **GitHub:** https://github.com/Walsssss
- **Plugin name:** `WalsonAltDetector`
- **Default storage:** SQLite

---

## Features

### Player and IP tracking

- Records player usernames and IP addresses.
- Keeps login history and IP association records.
- Finds usernames associated through shared IP addresses.
- Displays recorded IP history, ISP, and available geolocation details.
- Supports SQLite and MySQL storage.
- Supports configurable retention. The supplied default configuration retains data indefinitely.

### Investigation tools

- `/alt check` shows related usernames and recorded IP history.
- `/alt scan` displays a paginated player/IP profile, including login and IP details.
- `/alt satellite` displays a paginated IP geolocation report.
- `/alt users` lists related usernames and their investigation notes.
- `/alt ips` lists IP addresses recorded for a target.
- `/alt putnote` adds or updates an investigation note for a username.
- `/alt removeuser` unlinks a username pair without deleting the underlying IP records or login history.
- `/alt removeip` unlinks one IP association from one username without deleting global IP information or login history.

### IP intelligence

- Supports the `IPWHOIS` provider (`https://ipwho.is/{ip}`) for geolocation information such as country, region, city, ISP, and ASN where returned by the provider.
- Supports the `IPWHO` provider (`https://api.ipwho.org/ip/{ip}`), requires an API key and can return VPN and Tor indicators.
- Caches geolocation results.
- Keeps VPN and Tor status.

WalsonAltDetector does not guarantee that every IP can be geolocated or classified.

### In-game staff notifications

- Configurable alerts. 
- Staff can toggle all personal notifications with `/alt notify`.
- Staff can configure individual event preferences with `/alt notifycustom`.
- Global notification event switches are controlled in `config.yml`.

### Discord integration

WalsonAltDetector uses a **JDA 5 bot** for Discord alerts and interactive staff controls. NOT A DISCORDSRV.

- Alert embeds.
- Configurable embed.
- Related usernames appear as a list, excluding the joining account and respecting username pairs unlinked with `/alt removeuser`.
- Existing investigation notes are shown beside related usernames.
- Ban, unban, kick, and note buttons.
- Ban and kick apply to the joining Minecraft player associated with the alert. 
- Separate Discord role allow-lists for ban, unban, kick, and note actions.
- Configurable action-log channel embeds and a local `discord-actions.log` file.
- Discord embed and action-log text can be customized in `discord-messages.yml`.

---

## Requirements

### Server runtime

- A Paper server compatible with **Minecraft/Paper 26.1.2** and plugin API version `26.1`.
- **Java 25**.
- Outbound network access if using IP geolocation providers or Discord notifications.

### Storage

- SQLite is enabled by default and requires no separate database server.
- MySQL is optional. Configure the MySQL connection in `config.yml` before selecting `MYSQL`.

### Optional integrations

- **LuckPerms** is optional. The plugin declares it as a soft dependency and uses it to check protected-player permissions when checking offline targets. Without LuckPerms, offline restricted-player permission checks may not be available.
- **Discord bot** is optional. Create a separate Discord application/bot and configure its token in `discord.yml` to use Discord alerts and buttons.
- DiscordSRV is not required for WalsonAltDetector's current dedicated JDA bot integration.

## Commands

### Main commands

| Command | Description | Permission |
|---|---|---|
| `/walsonalt help` | Displays the command list. | `walsonalt.help` |
| `/walsonalt info` | Displays plugin version, storage type/status, and tracking status. | `walsonalt.info` |
| `/walsonalt reload` | Reloads plugin configuration, messages, and Discord settings. | `walsonalt.reload` |

### Alt investigation commands

| Command | Description | Permission |
|---|---|---|
| `/alt check <username\|ip>` | Shows related accounts and recorded IP history. | `walsonalt.check` |
| `/alt scan <username\|ip> [page]` | Displays a detailed paginated player or IP profile. | `walsonalt.scan` |
| `/alt satellite <username\|ip> [page]` | Displays a paginated geolocation/IP intelligence report. | `walsonalt.satellite` |
| `/alt users <username\|ip>` | Lists related usernames and their notes. | `walsonalt.users` |
| `/alt ips <username\|ip>` | Lists IP addresses recorded for a target. | `walsonalt.ips` |
| `/alt removeuser <username> <associated-username>` | Unlinks the username pair in both directions. It does not erase login history or IP records. | `walsonalt.remove` |
| `/alt removeip <username> <ip>` | Removes one IP association from one username. It does not erase global IP information or login history. | `walsonalt.remove` |
| `/alt putnote <username> <note>` | Adds or updates a note for a username. Notes are limited to 500 characters. | `walsonalt.putnote` |

### Staff notification commands

| Command | Description | Permission |
|---|---|---|
| `/alt notify` | Toggles all personal in-game staff notifications. Player command only. | `walsonalt.notify.toggle` |
| `/alt notifycustom` | Opens the individual notification preference GUI. Player command only. | `walsonalt.notify.toggle` |

`/alt scan` and `/alt satellite` support page navigation. The page argument is optional and defaults to page 1.

---

## Permissions

The following permission nodes are declared in `plugin.yml`.

### Command and notification permissions

| Permission | Default | Purpose |
|---|---:|---|
| `walsonalt.help` | Everyone | Access `/walsonalt help`. |
| `walsonalt.info` | OP | Access `/walsonalt info`. |
| `walsonalt.reload` | OP | Access `/walsonalt reload`. |
| `walsonalt.check` | OP | Access `/alt check`. |
| `walsonalt.scan` | OP | Access `/alt scan`. |
| `walsonalt.satellite` | OP | Access `/alt satellite`. |
| `walsonalt.users` | OP | Access `/alt users`. |
| `walsonalt.ips` | OP | Access `/alt ips`. |
| `walsonalt.remove` | OP | Access `/alt removeuser` and `/alt removeip`. |
| `walsonalt.putnote` | OP | Access `/alt putnote`. |
| `walsonalt.notify` | OP | Receive in-game staff event notifications, subject to personal and global notification settings. |
| `walsonalt.notify.toggle` | OP | Access `/alt notify` and `/alt notifycustom`. |

### Restricted-target permissions

These nodes are assigned to a player whose records should be protected from the corresponding staff lookup. Their default is `false`.

| Permission | Default | Effect |
|---|---:|---|
| `walsonalt.check.restricted` | False | Prevents staff from checking this player's alternate accounts. |
| `walsonalt.scan.restricted` | False | Prevents staff from scanning this player's profile. |
| `walsonalt.satelite.restricted` | False | Prevents staff from viewing this player's satellite report. |

**Important:** 
The `walsonalt.admin` node is also declared with default OP in `plugin.yml`

### Discord action roles

Discord permissions are configured separately from Minecraft permission nodes. Set Discord role IDs in `discord.yml` under each action:

- `discord.actions.ban.role-ids`
- `discord.actions.unban.role-ids`
- `discord.actions.kick.role-ids`
- `discord.actions.note.role-ids`

An empty role list denies that action to everyone. 

---

## Configuration guides

### `config.yml`

This is the main plugin configuration.

#### Storage selection

SQLite is the default:

```yaml
storage:
  type: SQLITE
  sqlite:
    filename: "database.db"
```

For MySQL, set `type: MYSQL` and fill in the connection details:

```yaml
storage:
  type: MYSQL
  mysql:
    host: "127.0.0.1"
    port: 3306
    database: "walson_altdetector"
    username: "your_username"
    password: "your_password"
    use-ssl: false
```

Keep database credentials private. Changing the storage type requires a server restart; `/walsonalt reload` does not migrate the database or switch the active storage connection.

#### Tracking and retention

The default configuration enables username tracking, IP tracking, and login history, with indefinite retention:

```yaml
tracking:
  usernames: true
  ip-addresses: true
  login-history: true
  retain-data-indefinitely: true
```

#### Geolocation provider

Choose the provider under `geolocation.provider`:

- `IPWHOIS`: uses `https://ipwho.is/{ip}`. The supplied comments describe country, region, city, ISP, and ASN information. VPN/Tor data depends on an eligible provider plan and endpoint support.
- `IPWHO`: uses `https://api.ipwho.org/ip/{ip}` and requires an API key in `geolocation.api-key`. The configured default authorization header is `Authorization` with prefix `Bearer `.

Example:

```yaml
geolocation:
  enabled: true
  provider: "IPWHO"
  api-key: "YOUR_API_KEY"
  api-key-header: "Authorization"
  api-key-prefix: "Bearer "
  detect:
    vpn: true
    tor: true
```
#### In-game notifications and IP masking

- `notifications.enabled` is the global master switch.
- `notifications.events` controls each event globally.
- `notifications.permission` determines which permission is required to receive staff alerts (default `walsonalt.notify`).
- `privacy.mask-ips-in-notifications` and `privacy.mask-ips-in-commands` control IP masking in those output contexts.

Per-staff event preferences are stored in `notification-preferences.yml` and can be changed through `/alt notifycustom`.

### `messages.yml`

Customize in-game command messages, help output, notification text, and report labels.

### `discord.yml`

Configure the dedicated Discord bot and its channels:

```yaml
discord:
  enabled: true
  bot-token: "YOUR_BOT_TOKEN"
  channel-id: "ALERT_CHANNEL_ID"
  logs:
    enabled: true
    channel-id: "ACTION_LOG_CHANNEL_ID"
```

Also configure event toggles, embed fields, and action-specific role IDs in this file. Keep the bot token private. Do not commit a real token to a public repository.

### `discord-messages.yml`

Customize Discord alert titles/descriptions, embed field labels, the action-taken message, and action-log embed text. Preserve the documented placeholders in the file unless you also change the source code that replaces them.

### `notification-preferences.yml`

This file is managed by the plugin. It stores individual staff notification preferences. Prefer changing these settings in-game with `/alt notifycustom` rather than editing the file while the server is running.

### Reloading configuration

Use `/walsonalt reload` to reload the plugin's configuration and message files, including `discord.yml` and `discord-messages.yml`. Storage type changes require a full server restart.

### Data protection

The plugin handles player identifiers, IP addresses, login history, and investigation notes. Limit access to the plugin data folder, database, backups, and Discord channels. Set retention and masking options according to your server's policies and applicable laws. IP geolocation and VPN/Tor classification are estimates supplied by third parties and should not be treated as conclusive proof of account ownership or misconduct.

---

## Troubleshooting

- **Plugin does not enable:** Check the server console for Java/Paper compatibility and database initialization errors.
- **Database connection fails:** Verify `storage.type`, SQLite file permissions, or MySQL host/port/database/credentials. Restart after changing storage type.
- **Geolocation shows Unknown:** Confirm `geolocation.enabled`, provider selection, API key requirements, outbound connectivity, provider quota, and whether the provider returns that field.
- **Discord bot does not connect:** Check `discord.enabled`, bot token, internet access, and console errors. Reset the token if it was exposed.
- **Discord alert is missing:** Check the event toggle, alert channel ID, bot channel permissions, and whether the event was detected.
- **Discord button is denied:** Confirm that the moderator has one of the role IDs configured for that specific action. Empty action role lists deny access.
- **Offline restricted-player check is unavailable:** Install and enable LuckPerms so the plugin can check offline target permissions.
- **A command is denied:** Verify the exact Minecraft permission node in the permissions section above.

---

## Copyright and license

Copyright © 2026 Walson. All rights reserved.

This project and its source code are proprietary unless a separate written license or permission from the copyright holder states otherwise. No permission is granted to copy, modify, redistribute, republish, sublicense, or commercially exploit this plugin or its source code without prior written permission from Walson.

Third-party libraries and services used by the project remain subject to their respective licenses and terms. This copyright notice does not replace or override those third-party licenses.

**Developer:** Walson  
**GitHub:** https://github.com/Walsssss
