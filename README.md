<p align="center">
  <img src="images/BANNER.png" alt="HardcoreBan Banner" width="800">
</p>

<p align="center">
  <a href="https://github.com/pcxgg/HardcoreBan/actions/workflows/ci.yml"><img src="https://github.com/pcxgg/HardcoreBan/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/pcxgg/HardcoreBan/releases"><img src="https://img.shields.io/github/v/release/pcxgg/HardcoreBan?style=flat" alt="Latest Release"></a>
</p>

HardcoreBan turns permanent hardcore death into a temporary ban. A player who dies in a hardcore
world is put into spectator mode, kicked a moment later and kept out until the ban runs out; then
they come back in survival. Everything beyond that (lives, escalating bans, spectating instead of
being banned, revives, statistics, webhooks, a ban menu, a Velocity lobby redirect) is optional
and off by default, so a fresh install behaves like 1.1.x.

Upgrading from 1.1.x? Read [Upgrading from 1.1.x](#upgrading-from-11x) first: the plugin, its jar
and its data folder have new names.

## Contents

- [Platforms](#platforms)
- [Installation](#installation)
- [Upgrading from 1.1.x](#upgrading-from-11x)
- [How it works](#how-it-works)
- [Commands](#commands)
- [Permissions](#permissions)
- [Configuration](#configuration)
- [Optional features](#optional-features)
- [Velocity](#velocity)
- [Storage](#storage)
- [PlaceholderAPI](#placeholderapi)
- [Building and testing](#building-and-testing)
- [What has been tested](#what-has-been-tested)

## Platforms

One backend jar, `HardcoreBan-<version>.jar`, for Spigot, Paper and Folia. It picks its scheduler
and text layer at startup. A second jar, `HardcoreBan-Velocity-<version>.jar`, is for a Velocity
proxy in front of the hardcore server.

| Platform | Target versions | Run on a real server |
|----------|-----------------|----------------------|
| Paper | 1.21.1 to 26.3 | 26.3 (build 273): full e2e suite |
| Folia | 1.21.x to 26.3 | 26.3 (build 30): full e2e suite |
| Spigot | 1.21.1 to 26.3 | 26.3 (BuildTools 4665-Spigot-bed90fc-227878d): full e2e suite |
| Velocity | 3.4.0 and later | not run on a real proxy (unit tests only) |

"Full e2e suite" means the seven plugwright cases listed under
[What has been tested](#what-has-been-tested). No 1.21.x or 26.1/26.2 server has been run; the
jar is compiled against the 1.21.1 API so that it links on those versions, but that is untested.

Requirements:

- Java 21 or newer (Minecraft 26.x servers need Java 25 themselves).
- Nothing else for a single server: SQLite and its driver are part of every Spigot and Paper
  server, and HikariCP is shaded into the jar.
- A MySQL or MariaDB database only if several servers, or a Velocity proxy, must share the bans.
- Optional: PlaceholderAPI, Floodgate.

## Installation

1. Download `HardcoreBan-<version>.jar` from the [releases](https://github.com/pcxgg/HardcoreBan/releases).
2. Put it in the server's `plugins` folder and start the server once.
3. Edit `plugins/HardcoreBan/config.yml`; at least `worlds.hardcore-worlds` and `ban-duration`.
4. Run `/hardcoreban reload` (the `storage` section needs a restart).

The plugin does not switch the server to hardcore mode; set `hardcore=true` in
`server.properties` if you want the vanilla hardcore hearts and death screen.

For a proxy network, see [Velocity](#velocity).

## Upgrading from 1.1.x

- **Remove `HardcoreBan-Paper.jar`.** The plugin is now called `HardcoreBan`, so both would load.
- **Data folder:** `plugins/HardcoreBan-Paper` becomes `plugins/HardcoreBan`. On first start the
  old `config.yml` is copied over; the old folder is left alone and can be deleted afterwards.
- **Config:** a 1.1.x `config.yml` is rewritten in the 2.0 layout. The original is kept as
  `config.1.1.x-backup.yml`. Your duration, world, spectator, kick delay, game mode and database
  settings are carried over; the old `messages:` section is moved to `messages.yml`. The console
  lists every value it moved and anything it could not place.
- **Database:** 1.1.x used MySQL only, so the upgraded config gets `storage.type: mysql` with your
  old `database:` settings under `storage.mysql`. On first start the 1.1.x table
  `hardcoreban_bans` is imported into the new tables (active bans stay active, expired ones go to
  the history) and then renamed to `hardcoreban_bans_v1_backup`.
- **Velocity:** replace the 1.1.x Velocity jar with `HardcoreBan-Velocity-<version>.jar`. Its
  config (`plugins/hardcoreban-velocity/config.yml`) is upgraded the same way; `hardcore-server`
  becomes the list `hardcore-servers`. The plugin-messaging channel between backend and proxy is
  gone: both read the same database.

Behaviour changes to be aware of:

- Deaths in the Nether and End of a hardcore world now ban as well
  (`worlds.include-dimensions: true`). Set it to `false` for the 1.1.x behaviour.
- `hardcoreban.bypass` is no longer given to operators. Grant it explicitly.
- Banned players are refused at login instead of being kicked after joining.
- Only players HardcoreBan itself put into spectator mode are switched back on return; staff in
  spectator mode are left alone.
- Bans longer than about 24.8 days now work (1.1.x silently did nothing for them).
- Removed commands: `clearall`, `debug`, `sql`, `directban`. `reset` still works, as an alias of
  `unban`. The permissions `hardcoreban.sql`, `.clearall`, `.debug` and `.reset` are gone;
  `hardcoreban.unban` replaces `.reset`.
- Message placeholders are MiniMessage tags now (`<time>`); the old `{time}` form is still
  understood.

## How it works

1. A player dies in a hardcore world (or its Nether or End).
2. The ban is recorded at once and kept in memory; the database write happens in the background
   and is retried until it succeeds, so a database hiccup never loses a ban.
3. The player is put into spectator mode and kicked `death.kick-delay-ticks` later.
4. Logins are checked before the player joins (`AsyncPlayerPreLoginEvent`), against the in-memory
   ban list. No database query ever runs on a server thread.
5. When the ban ends, a player who is online (spectator mode) is restored at once; one who is
   offline gets their game mode back when they next join.

If the ban list has never been read (database down since startup), `fail-closed: true` refuses
every login with a "try again later" message; bans that are already loaded are always enforced.

## Commands

`/hardcoreban`, aliases `/hcb` and `/hcban`. Durations look like `30m`, `12h`, `7d`, `1d12h`, `2w`
or `permanent`. Player names are looked up in HardcoreBan's own records, so offline players work.

| Command | Permission | Description |
|---------|------------|-------------|
| `/hcb ban <player> <duration> [reason]` | `hardcoreban.ban` | Ban a player (kicks them if online) |
| `/hcb unban <player> [reason]` (`pardon`, `reset`) | `hardcoreban.unban` | Lift a ban |
| `/hcb check [player]` | `hardcoreban.check` | Is a player banned, and for how long |
| `/hcb list [page]` | `hardcoreban.list` | Active bans |
| `/hcb history <player>` | `hardcoreban.history` | Past bans: cause, world, place, who lifted them |
| `/hcb lives <player> [add\|set\|remove <amount>]` | `hardcoreban.lives` | Show or change lives |
| `/hcb revive <player> [reason]` | `hardcoreban.revive`, or `hardcoreban.revive.item` with a revive item | Revive a banned player |
| `/hcb reviveitem <player> [amount]` | `hardcoreban.reviveitem` | Give revive items |
| `/hcb gui [page]` (`menu`) | `hardcoreban.gui` | Menu of active bans: pardon, extend, shorten, history |
| `/hcb stats [player]` | `hardcoreban.stats` (`.others` for other players) | Deaths, bans, survival times |
| `/hcb top <deaths\|survival\|bans> [page]` | `hardcoreban.top` | Top lists |
| `/hcb display <actionbar\|bossbar> <on\|off>` | `hardcoreban.display` | Switch your own displays |
| `/hcb reload` | `hardcoreban.reload` | Reload `config.yml` and the messages |
| `/hcb info` | `hardcoreban.info` | Version, platform, database state |

`display` only shows up while a display is enabled, and `revive` only shows up for players without
`hardcoreban.revive` while the revive item is enabled. `gui`, `stats` and `top` can be switched off
in `config.yml` (`admin-gui.enabled`, `stats.enabled`); they are on by default.

## Permissions

| Permission | Default | |
|------------|---------|---|
| `hardcoreban.admin` | op | All commands below |
| `hardcoreban.ban`, `.unban`, `.check`, `.list`, `.history`, `.lives`, `.gui`, `.reload`, `.info` | op | The command of that name |
| `hardcoreban.revive` | op | Revive without an item |
| `hardcoreban.reviveitem` | op | Give revive items |
| `hardcoreban.stats.others` | op | Statistics of other players |
| `hardcoreban.revive.item` | everyone | Revive while holding a revive item |
| `hardcoreban.stats`, `.top`, `.display` | everyone | Own statistics, top lists, own displays |
| `hardcoreban.bypass` | nobody | Deaths never ban this player. Not given to operators |
| `hardcoreban.rank.<name>` | nobody | Puts the player in a rank from `ranks:` |

The bypass is checked at death. A ban issued with `/hcb ban` applies to bypass players too.

## Configuration

`plugins/HardcoreBan/config.yml` is commented in full; this is the part a plain install needs.

```yaml
language: "en"            # en, de, es, fr, it, pl
ban-duration: "24h"       # 30m, 12h, 7d, 1d12h, 2w, permanent

worlds:
  hardcore-worlds:
    - "world"
  include-dimensions: true   # also world_nether and world_the_end
  affect-all-worlds: false

death:
  set-spectator: true
  kick-delay-ticks: 60

reset-gamemode: "SURVIVAL"
fail-closed: true
debug: false

storage:
  type: "sqlite"             # or mysql
  table-prefix: "hardcoreban_"
  refresh-interval-seconds: 30
  retry-interval-seconds: 10
  sqlite:
    file: "bans.db"
  mysql:
    host: "localhost"
    port: 3306
    database: "minecraft"
    username: "root"
    password: ""
    ssl: false
    properties: {}           # extra JDBC driver properties
  pool:
    maximum-size: 2
    connection-timeout-ms: 5000
```

Messages are in `messages.yml` (MiniMessage). With `language` set to anything but `en`,
`messages_<language>.yml` is written to the folder on first use; keys it lacks fall back to
English. The German, Spanish, French, Italian and Polish files were drafted by machine. Everything
players and staff read comes from these files, including the help texts and the duration units
(`unit-day` and so on); console log lines and the values passed to webhooks and command hooks stay
in English. The Velocity plugin's few messages are in its own `config.yml`.

A value that cannot be used is replaced by its default and reported in the console and by
`/hcb reload`; it never stops the plugin.

A `config.yml` that is not valid YAML does not switch the plugin off either. `/hcb reload` keeps
the settings in force. At startup the plugin uses `config.last-good.yml`, a copy of the last
`config.yml` that loaded, and says so loudly in the console. Without that copy it runs on the
defaults with `fail-closed` on and no database, so every login is refused until `config.yml` is
fixed and the server restarted. The Velocity plugin behaves the same way; without a copy it refuses
connections to the default `hardcore` server. A broken messages file only loses its edits: the
bundled messages are used.

## Optional features

Each has its own commented section in `config.yml`. All are off by default except `admin-gui` and
`stats`, which only add commands.

| Section | What it does |
|---------|--------------|
| `escalation` | `ladder` mode: each ban lasts longer (`1h`, `6h`, `1d`, `7d` by default); the level drops after `decay-after` without a death. |
| `lives` | A death costs a life; only the last one bans. Lives after a ban, regeneration over time, and an optional life for killing another player (`killer-reward`, with a same-victim cooldown). |
| `ranks` | `hardcoreban.rank.<name>` sets a ban length, ladder or lives per rank; the highest priority wins. |
| `grace-period` | Deaths in a new player's first minutes do not count. |
| `death-causes` | Choose which deaths count: player, entity, environment, void, other. |
| `combat-log` | Leaving within `tag-seconds` of being hit counts as a death. Kicks and shutdowns never count. |
| `spectator-mode` | The player stays online as a spectator for the length of the ban instead of being kicked, also across relogs, then is put back at their death spot, spawn, bed, where they are, or a fixed location. `/hcb ban` still keeps players out. |
| `revive` | `/hcb revive` for staff; a craftable or given revive item (default `NETHER_STAR`, name, model data, item model, optional recipe and XP cost) lets players revive each other. |
| `displays` | Action-bar lives counter, and a boss bar counting down spectator time, combat tag or grace period. Players can switch either off with `/hcb display`. |
| `effects` | Harmless lightning on a ban or a lost life; lives prefix in the player list. |
| `admin-gui` | `/hcb gui` on or off, and the step sizes of its extend/shorten buttons. |
| `stats` | `/hcb stats` and `/hcb top` on or off. Deaths and survival times are recorded either way. |
| `webhooks` | Discord messages on ban, unban, revive and expiry, sent in the background. Placeholders: `{player}`, `{uuid}`, `{duration}`, `{time}`, `{reason}`, `{by}`, `{source}`, `{level}`, `{cause}`, `{world}`. Mentions are disabled. With several servers sharing MySQL, every server with the ban loaded posts the expiry: turn `expire` off on all but one. |
| `command-hooks` | Console commands on ban, first return after a ban, revive and life lost; or `replace-ban` to hand bans to another plugin. Placeholders as for webhooks plus `{duration_compact}` (`1d2h`), and `{lives}`, `{max}` for lives. Values are cleaned to letters, digits, spaces and `_ . - , : ! ?` (at most 100 characters), so they cannot add a command; put `{reason}` last. |

Bedrock players (Floodgate installed): names work with or without the Floodgate prefix in
commands and tab completion. A prefix other than `.`, `-` or `_` is stripped from `{player}` in
command hooks.

## Velocity

The proxy plugin keeps banned players off the hardcore servers before they get there. It only
reads bans; the backend issues them. It needs the backend servers and the proxy to share one
MySQL or MariaDB database. With SQLite on the backend, each server enforces its own bans; leave
the proxy's `storage.type` at `none`, and the proxy plugin says at startup that it enforces nothing.

1. Set `storage.type: mysql` on every backend server, all pointing at the same database.
2. Put `HardcoreBan-Velocity-<version>.jar` in the proxy's `plugins` folder and start it once.
3. In `plugins/hardcoreban-velocity/config.yml` set `storage.type: mysql`, the same database and
   `table-prefix`, and the `hardcore-servers` (names from `velocity.toml`).

```yaml
hardcore-servers:
  - "hardcore"
redirect-server: ""     # a lobby to send banned players to instead of refusing them
fail-closed: true
stale-after: "2m"       # how old the last read of the ban list may be
storage:
  type: "mysql"         # or none
  table-prefix: "hardcoreban_"
  refresh-interval-seconds: 10
  mysql: { host: "localhost", port: 3306, database: "minecraft", username: "root", password: "" }
```

Commands: `/vhardcoreban` (`/vhcb`) `check <player>`, `list`, `status`, `reload`, all under
`hardcoreban.admin`. Players serving a ban as a spectator (`spectator-mode`) are let through.

The proxy's view of new bans lags by up to `refresh-interval-seconds`; the backend's own pre-login
check covers that gap.

## Storage

SQLite (`plugins/HardcoreBan/bans.db`) is the default. MySQL and MariaDB are supported for shared
bans; the MySQL driver comes with Spigot and Paper and is shaded into the Velocity jar.

Tables (with the default prefix `hardcoreban_`): `schema_version`, `active_bans`, `ban_history`
(cause, world, coordinates, length, who lifted a ban and why), `players` (lives, levels,
statistics, display choices) and `deaths`. The schema is versioned and migrated on startup.

Clocks: with MySQL, ban times are taken from the database server's clock, so the hosts of the
backend servers and the proxy need not agree on the time. With SQLite the local clock is used.

## PlaceholderAPI

With PlaceholderAPI installed: `%hardcoreban_<name>%` with `lives`, `max_lives`, `status`
(alive, banned, spectator), `time_remaining`, `time_remaining_seconds`, `ban_level`, `deaths`,
`bans`, `last_cause`, `current_life`, `longest_life`, `lives_prefix`, and
`top_<deaths|survival|bans>_<n>_name` / `_value`.

## Building and testing

```bash
git clone https://github.com/pcxgg/HardcoreBan.git
cd HardcoreBan
./gradlew build
```

The jars are `hardcoreban-backend/build/libs/HardcoreBan-<version>.jar` and
`hardcoreban-velocity/build/libs/HardcoreBan-Velocity-<version>.jar`. Building needs JDK 25 (the
tests run on the Minecraft 26.3 API); the plugin itself is Java 21 bytecode.

The build uses pcxgg forks of MockBukkit and plugwright for Minecraft 26.3, which are not
published. CI builds them with `.github/actions/bootstrap-forks`; locally, publish them to
`~/.m2` the same way.

End-to-end tests boot a real server and drive it with bots. They need a plugwright checkout next
to this repository (`../plugwright`):

```bash
./gradlew :hardcoreban-backend:plugwrightTest          # Paper 26.3, every spec
./gradlew :hardcoreban-backend:plugwrightTestFeatures  # Paper 26.3 with lives and combat log on
./gradlew :hardcoreban-backend:plugwrightTestFolia     # Folia 26.3 build 30, every spec
./gradlew :hardcoreban-backend:plugwrightTestSpigot -PspigotJar=/path/to/spigot-26.3.jar
```

Without `-PspigotJar` the Spigot task builds Spigot build 4665 with BuildTools build 201 once
(needs git and network). The Folia jar and BuildTools are pinned to those builds and checked
against their SHA-256. `-PtestFiles=<spec>` picks a single spec; ports are set with `-Pe2ePort`, `-Pe2eFoliaPort`,
`-Pe2eSpigotPort` and the matching `...RconPort` properties. CI runs the unit tests only, not the
e2e suites.

## What has been tested

On real servers (plugwright, SQLite, default config with a 15 s ban), on Paper 26.3, Folia 26.3
and Spigot 26.3 alike, all seven cases pass:

- a death in the hardcore world: spectator, kick, refused at login, `/hcb unban`, back in survival
- a death ban runs out on its own and the player is restored
- `/hcb ban` kicks an online player, and a short ban expires
- a death in the hardcore world's Nether is banned
- `hardcoreban.bypass` players are not banned
- operators are not exempt by default
- staff in spectator mode are not switched to survival when they join

A second Paper 26.3 server (`plugwrightTestFeatures`, ports 25587/25597; lives 2 of 2 and combat
logging on, spectator mode switched on by the spec that needs it) runs five feature cases, which
pass:

- lives: the first death costs a life and the player plays on; the last one bans
- spectator mode: the player stays online as a spectator, also across a relog, and is back in
  survival when the time is up
- `/hcb revive` lifts a death ban and the player can join again
- leaving right after a mob hit counts as a death and bans
- the ban menu: picking up, shift-clicking, swapping to the hotbar and dropping take nothing out

Unit tests only (JUnit, MockBukkit on the 26.3 API):

- the other optional features (escalation, ranks, grace period, death-cause filters, the revive
  item, displays, effects, webhooks, command hooks, PlaceholderAPI, Floodgate), and the features
  above on Folia and Spigot
- the Spigot action bar, boss bar and player-list name (the Spigot chat, kick and login-refusal
  texts did run on the real Spigot server)
- Paper and Spigot 1.21.x, and Paper with Adventure 4: not run anywhere
- the Velocity plugin: not run on a real proxy
- MySQL: the storage tests ran against a local MariaDB 10.11; no server or proxy has been run on
  MySQL
- real Discord, PlaceholderAPI and Floodgate: stand-ins in tests

## License

MIT; see [LICENSE](LICENSE).
