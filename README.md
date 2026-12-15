<p align="center">
  <img src="images/BANNER.png" alt="HardcoreBan" width="800">
</p>

<p align="center">
  <a href="https://github.com/pcxgg/hardcoreban/actions/workflows/ci.yml"><img src="https://github.com/pcxgg/hardcoreban/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/pcxgg/hardcoreban/releases"><img src="https://img.shields.io/github/v/release/pcxgg/hardcoreban?style=flat" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Spigot%20%7C%20Paper%20%7C%20Folia-1.21%2B-blue" alt="Spigot, Paper and Folia 1.21+">
  <img src="https://img.shields.io/badge/Java-21%2B-orange" alt="Java 21+">
</p>

HardcoreBan makes death in a hardcore world cost something without ending the game for good. A
player who dies is put into spectator mode, kicked a moment later and kept out until their ban
runs out; then they come back in survival. Out of the box that is all it does: a timed death ban
that works on a single server with no database to set up.

From there you can shape how harsh your server is: several lives, bans that grow with every death,
spectating instead of being kicked, revives, combat-log punishment, ranks with their own rules,
statistics, Discord webhooks and a Velocity plugin that keeps banned players off the hardcore
servers of a network.

## Contents

- [Downloads](#downloads)
- [Platforms](#platforms)
- [Installation](#installation)
- [How it works](#how-it-works)
- [Commands](#commands)
- [Permissions](#permissions)
- [Configuration](#configuration)
- [Optional features](#optional-features)
- [Velocity](#velocity)
- [Storage](#storage)
- [PlaceholderAPI](#placeholderapi)
- [Update notices](#update-notices)
- [Metrics](#metrics)
- [Building and testing](#building-and-testing)
- [Support](#support)

## Downloads

Every jar is attached to each [GitHub release](https://github.com/pcxgg/hardcoreban/releases).

| Jar | Goes on | Needed when |
|-----|---------|-------------|
| `HardcoreBan-<version>.jar` | Spigot, Paper or Folia server | Always |
| `HardcoreBan-Velocity-<version>.jar` | Velocity proxy | You run a network and want banned players stopped at the proxy |

The SpigotMC page carries the server jar only; the Velocity jar is on GitHub.

## Platforms

One backend jar, `HardcoreBan-<version>.jar`, for Spigot, Paper and Folia. It picks its scheduler
and text layer at startup. A second jar, `HardcoreBan-Velocity-<version>.jar`, is for a Velocity
proxy in front of the hardcore server.

| Platform | Versions |
|----------|----------|
| Paper | 1.21.1 to 26.3 |
| Folia | 1.21.x to 26.3 |
| Spigot | 1.21.1 to 26.3 |
| Velocity | 3.4.0 and later |

Every release is tested by hand and by an automated end-to-end suite that boots real Paper, Folia
and Spigot servers and plays through them with bots.

Requirements:

- Java 21 or newer (Minecraft 26.x servers need Java 25 themselves).
- Nothing else for a single server: SQLite and its driver are part of every Spigot and Paper
  server, and HikariCP is shaded into the jar.
- A MySQL or MariaDB database only if several servers, or a Velocity proxy, must share the bans.
- Optional: PlaceholderAPI, Floodgate.

## Installation

1. Download `HardcoreBan-<version>.jar` (see [Downloads](#downloads)).
2. Put it in the server's `plugins` folder and start the server once.
3. Edit `plugins/HardcoreBan/config.yml`; at least `worlds.hardcore-worlds` and `ban-duration`.
4. Run `/hardcoreban reload` (the `storage` section needs a restart).

The plugin does not switch the server to hardcore mode; set `hardcore=true` in
`server.properties` if you want the vanilla hardcore hearts and death screen.

For a proxy network, see [Velocity](#velocity).

Upgrading from 1.1.x? The plugin, its jar and its data folder have new names, and your config and
bans are migrated on first start. The steps are in the [changelog](CHANGELOG.md).

## How it works

1. A player dies in a hardcore world (or its Nether or End).
2. The ban is recorded at once and kept in memory; the database write happens in the background
   and is retried until it succeeds, so a database hiccup never loses a ban.
3. The player is put into spectator mode and kicked `death.kick-delay-ticks` later; with
   `death.set-spectator: false` they are kicked at once.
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
| `/hcb changelog` | `hardcoreban.changelog` | The recent releases and what changed |
| `/hcb language download <code>` | `hardcoreban.language` | Download a translation of the messages |
| `/hcb report [notes]` | `hardcoreban.report` | Show an error report, and send it with `/hcb report confirm` |

`display` only shows up while a display is enabled, and `revive` only shows up for players without
`hardcoreban.revive` while the revive item is enabled. `gui`, `stats` and `top` can be switched off
in `config.yml` (`admin-gui.enabled`, `stats.enabled`); they are on by default. `changelog`,
`language` and `report` have their switches under `service` (see [Update notices](#update-notices));
while one is off, the command is left out of help and tab completion and names the switch when run.

## Permissions

| Permission | Default | |
|------------|---------|---|
| `hardcoreban.admin` | op | All commands below |
| `hardcoreban.ban`, `.unban`, `.check`, `.list`, `.history`, `.lives`, `.gui`, `.reload`, `.info` | op | The command of that name |
| `hardcoreban.revive` | op | Revive without an item |
| `hardcoreban.reviveitem` | op | Give revive items |
| `hardcoreban.changelog`, `.language`, `.report` | op | The command of that name |
| `hardcoreban.notify` | op | A notice on join about a newer release, announcements and known problems |
| `hardcoreban.stats.others` | op | Statistics of other players |
| `hardcoreban.revive.item` | everyone | Revive while holding a revive item |
| `hardcoreban.stats`, `.top`, `.display` | everyone | Own statistics, top lists, own displays |
| `hardcoreban.bypass` | nobody | Deaths never ban this player. Not given to operators |
| `hardcoreban.rank.<name>` | nobody | Puts the player in a rank from `ranks:` |

The bypass is checked at death. A ban issued with `/hcb ban` applies to bypass players too.

## Configuration

`plugins/HardcoreBan/config.yml` is commented in full; this is the part a plain install needs.

```yaml
language: "en"            # en, de, es, fr, it, pl, or one from /hcb language download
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

service:                     # update notices from api.pcx.sh; nothing about the server is sent
  enabled: true
  updates: true
  announcements: true
  compatibility: true
  changelog: true
  languages: true
  reports: true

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
    ssl-verify: true         # with ssl: check the server's certificate (see Storage)
    properties: {}           # extra JDBC driver properties
  pool:
    maximum-size: 2
    connection-timeout-ms: 5000
```

Messages are in `messages.yml` (MiniMessage). With `language` set to anything but `en`,
`messages_<language>.yml` is written to the folder on first use; keys it lacks fall back to
English. The German, Spanish, French, Italian and Polish files were drafted by machine. Other
languages can be downloaded with `/hcb language download <code>` and then set in `language`. Everything
players and staff read comes from these files, including the help texts and the duration units
(`unit-day` and so on); console log lines stay in English. The `{cause}` and `{source}`
values passed to webhooks and command hooks follow the `language` setting, so a script that
matches on them should be written for the language you use. The Velocity plugin's few messages are in its own `config.yml`.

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
commands and tab completion. In command hooks a Floodgate prefix other than `.`, `-` or `_` is
removed from `{player}` by the cleaning described above.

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

The JDBC driver: Velocity ships none, so the jar carries MariaDB Connector/J, which talks to MySQL
and MariaDB servers. It is an unmodified, separate jar inside the plugin jar (LGPL-2.1, see
`THIRD-PARTY-NOTICES.txt` in the jar), copied to `plugins/hardcoreban-velocity/libraries/` and
loaded on its own at start-up; the console names the driver in use. To use another driver, such as
a newer MariaDB Connector/J or MySQL Connector/J, put its jar in `plugins/hardcoreban-velocity/driver/`.
MySQL 8 and later with the default `caching_sha2_password` users and `ssl: false` needs
`allowPublicKeyRetrieval: "true"` under `storage.mysql.properties` (or `ssl: true`), as with any
driver. With `ssl: true` the proxy checks the database's certificate as the backend does (see
[Encrypted connections](#encrypted-connections)); the bundled driver takes your own authority as
`serverSslCert: "/path/to/db-ca.pem"` under `storage.mysql.properties`.

Commands: `/vhardcoreban` (`/vhcb`) `check <player>`, `list [page]`, `status`, `reload`, all under
`hardcoreban.admin`. Players serving a ban as a spectator (`spectator-mode`) are let through.

The proxy's view of new bans lags by up to `refresh-interval-seconds`; the backend's own pre-login
check covers that gap.

## Storage

SQLite (`plugins/HardcoreBan/bans.db`) is the default. MySQL and MariaDB are supported for shared
bans; the server's own driver is used on Spigot and Paper (both ship MySQL Connector/J), and the
Velocity jar brings MariaDB Connector/J (see [Velocity](#velocity)).

Tables (with the default prefix `hardcoreban_`): `schema_version`, `active_bans`, `ban_history`
(cause, world, coordinates, length, who lifted a ban and why), `players` (lives, levels,
statistics, display choices) and `deaths`. The schema is versioned and migrated on startup.

Clocks: with MySQL, ban times are taken from the database server's clock, so the hosts of the
backend servers and the proxy need not agree on the time. With SQLite the local clock is used.

### Encrypted connections

`storage.mysql.ssl: true` encrypts the connection to MySQL or MariaDB. With `ssl-verify: true`
(the default) HardcoreBan also checks the database server's certificate and that it was issued for
`storage.mysql.host`, so nobody between the server and the database can pose as it. The
certificate must come from an authority Java trusts (a managed database's usually does), or you
name your own authority under `storage.mysql.properties`:

```yaml
    ssl: true
    ssl-verify: true
    properties:
      # Spigot and Paper (MySQL Connector/J): a trust store holding the authority's certificate,
      # made with: keytool -importcert -file db-ca.pem -keystore db-trust.p12 -storetype PKCS12
      trustCertificateKeyStoreUrl: "file:/path/to/db-trust.p12"
      trustCertificateKeyStoreType: "PKCS12"
      trustCertificateKeyStorePassword: "the store's password"
      # Velocity (the bundled MariaDB Connector/J): the authority's PEM file
      # serverSslCert: "/path/to/db-ca.pem"
```

`host` must be a name in the certificate: a certificate for `db.example.net` is refused when
`host` is its IP address. `ssl-verify: false` encrypts without checking who answers; use it only
on a network you trust.

Upgrading from 2.1.1 or older: a `config.yml` with `ssl` on (`true`, `yes` or `on`, quoted or not)
gets `ssl-verify: false` written next to it, so it keeps connecting exactly as before, and the
console warns about it once. Switch it to `true` once the database's certificate is trusted. A
config with `ssl: false` gets `ssl-verify: true`, which only matters once `ssl` is switched on. An
upgrade never switches the check on by itself: a file HardcoreBan cannot add the line to (a
`mysql: {...}` section on one line), and the `config.last-good.yml` copy an older version saved,
keep connecting unchecked and the console says so on every start until `ssl-verify` is set.

When the check refuses the database, the console says that the certificate could not be
verified, what to change, and then the driver's own words.

## PlaceholderAPI

With PlaceholderAPI installed: `%hardcoreban_<name>%` with `lives`, `max_lives`, `status`
(alive, banned, spectator), `time_remaining`, `time_remaining_seconds`, `ban_level`, `deaths`,
`bans`, `last_cause`, `current_life`, `longest_life`, `lives_prefix`, and
`top_<deaths|survival|bans>_<n>_name` / `_value`.

## Update notices

At start-up and every six hours HardcoreBan asks the PCX service (`api.pcx.sh`) one question:
what is new for HardcoreBan. Nothing about your server is sent. The answer is logged in the
console, and players with `hardcoreban.notify` are told when they join:

- a newer release, with a link to it;
- a warning when your Minecraft version needs a newer HardcoreBan, or when your version has a
  known problem;
- announcements from the author, each one once.

When the service cannot be reached, nothing changes and nothing is shown. Switch it all off with
`service.enabled: false`, or one part at a time under `service` in `config.yml`. `/hcb reload`
applies the switches at once: switching `updates`, `announcements` or `compatibility` on asks the
service right away, and switching all three off stops the six-hourly check.

Three commands use the service only when an admin runs them: `/hcb changelog` lists the recent
releases; `/hcb language download <code>` fetches a translation, checks it against its SHA-256
and saves it as `messages_<code>.yml` (an edited copy is kept as a backup first); and
`/hcb report [notes]` prepares an error report with the last error, the server and Java versions,
and `config.yml` with passwords, addresses and links stripped. You see it first (every line is in
`plugins/HardcoreBan/report-preview.txt`), and it is only sent with `/hcb report confirm`. The
answer is a private link at `paste.pcx.sh`, which you can pass on with a bug report; reports are
deleted after 30 days.

## Metrics

HardcoreBan uses [bStats](https://bstats.org/plugin/bukkit/HardcoreBan/35905) to collect anonymous
usage statistics (server count, versions and so on). No personal or server-identifying data is
collected. To opt out, set `enabled: false` in `plugins/bStats/config.yml`; that switches bStats
off for every plugin on the server.

## Building and testing

```bash
git clone https://github.com/pcxgg/hardcoreban.git
cd hardcoreban
./gradlew build
```

The jars are `hardcoreban-backend/build/libs/HardcoreBan-<version>.jar` and
`hardcoreban-velocity/build/libs/HardcoreBan-Velocity-<version>.jar`. Building needs JDK 25 (the
tests run on the Minecraft 26.3 API); the plugin itself is Java 21 bytecode.

The tests use pcxgg forks of MockBukkit and plugwright for Minecraft 26.3 (the test kit), which
are private: with a read token for `repo.pcx.sh` (`PCX_REPO_TOKEN`, or `pcxPassword=<token>` in
`~/.gradle/gradle.properties`) the build fetches them from `https://repo.pcx.sh/private` and reads
Maven Central and the Gradle Plugin Portal through their caches on `repo.pcx.sh`. Without a token
it uses Maven Central and the Plugin Portal directly, leaves the end-to-end tasks out, and needs the
public MockBukkit fork in `~/.m2` (`publishToMavenLocal` in a checkout of
[pcxgg/MockBukkit](https://github.com/pcxgg/MockBukkit), branch `minecraft/v26.3`) for the unit
tests; `-PtestKit=false` does the same with a token. `-PplugwrightKitDir=<plugwright-kit checkout>`
uses a live checkout of the kit instead: its Gradle plugin and MockBukkit from `~/.m2`
(`publishToMavenLocal`) and its `runner-package` linked into the e2e workspace.

End-to-end tests boot a real server and drive it with bots (plugwright, with its test kit). The
runner, `@plugwright/runner`, is installed from its tarball on `repo.pcx.sh` (checked against the
SHA-256 pinned in the build). Every environment runs an error watcher: an ERROR line or stack trace
that names HardcoreBan fails the test that was running.

```bash
./gradlew :hardcoreban-backend:plugwrightTest          # Paper 26.3: core specs, smoke, the menu map
./gradlew :hardcoreban-backend:plugwrightTestFolia     # the same on Folia 26.3 build 30
./gradlew :hardcoreban-backend:plugwrightTestSpigot -PspigotJar=/path/to/spigot-26.3.jar
./gradlew :hardcoreban-backend:plugwrightTestFeatures  # Paper 26.3 with lives and combat log on
./gradlew :hardcoreban-backend:plugwrightTestFeaturesFolia   # the feature specs on Folia 26.3
./gradlew :hardcoreban-backend:plugwrightTestFeaturesSpigot  # the feature specs on Spigot 26.3
./gradlew :hardcoreban-backend:plugwrightTestHardcore  # Paper 26.3 with hardcore=true in server.properties
```

What they cover: a death in the hardcore world (and its Nether) bans, kicks and refuses the
player until the ban ends or an admin lifts it; admin bans; `hardcoreban.bypass`; staff in
spectator mode; lives, revive, spectator mode, combat logging and the displays (features); the
vanilla `hardcore=true` death screen (hardcore); the PCX service commands against a local
stand-in; and the admin menu (`/hcb gui`), crawled and compared with
`src/test/e2e/snapshots/menus.menu.json`.

Suites that run only when asked:

```bash
./gradlew :hardcoreban-backend:e2eFuzz     # GUI fuzzer on /hcb gui and each ban's menu (Paper, Folia, Spigot)
./gradlew :hardcoreban-backend:e2eLoad     # 25 bots for 2 minutes (Paper, Folia, Spigot)
./gradlew :hardcoreban-backend:e2eSoak     # the same for 30 minutes, heap trend after GC
./gradlew :hardcoreban-backend:e2eMatrix -Pe2eJava21Home=/path/to/jdk-21   # smoke suite on every supported version
./gradlew :hardcoreban-backend:plugwrightTestProxy -Pe2eJava21Home=/path/to/jdk-21 -Pspigot1214Jar=/path/to/spigot-1.21.4.jar
    # two Velocity networks, each with a lobby and two hardcore servers on one MariaDB
```

The fuzzer tries every click a client can send on every slot of the menus and fails on any item
gained, moved or put into a menu. The load and soak runs use the player commands `/hcb stats`,
`/hcb top` and `/hcb help` and fail on tick rate, tick time, a disconnect or a bot death. The
matrix runs Paper 1.21.1, 1.21.4, 1.21.11, 26.1.2, 26.2 and 26.3, Folia 1.21.4 to 26.3, and
Spigot at the same versions for the jars given (`-Pspigot1211Jar`, `-Pspigot1214Jar`,
`-Pspigot12111Jar`, `-Pspigot2612Jar`, `-Pspigot262Jar`, `-PspigotJar`). The proxy suite checks
that the Velocity jar reads the backends' bans from MariaDB and keeps a banned player off the
hardcore servers until the ban is lifted: refused, on Velocity with modern forwarding in front of
Paper and Folia 26.3; sent to the lobby (`redirect-server`), on Velocity with legacy forwarding in
front of Spigot and Paper 1.21.4 (left out without the JDK 21 and the Spigot 1.21.4 jar). It needs
MariaDB installed (it starts a throwaway one per network). `-Pe2eProxyDbExternal
-Pe2eProxyDbPort=<port>` uses a MySQL or MariaDB server of your own instead (database, user and
password `plugwright`), which is how the Velocity jar's MariaDB driver is checked against MySQL 8.

The bots are not the real game client, so two more tasks drive the real Minecraft 26.3 client
through the PCX screenshot kit (a checkout next to this repository, `../screenshot-kit`, or
`-PscreenshotKit=<dir>`), in a hidden display against a local Paper 26.3 server with this build's
jar. They need no test kit, run locally and before a release, never in CI:

```bash
./gradlew :hardcoreban-backend:e2eClientSmoke    # every menu and HUD element opens, no kick, no client or server error
./gradlew :hardcoreban-backend:e2eClientVisual   # every picture the same as the approved one
./gradlew :hardcoreban-backend:e2eClientVisual -PclientUpdate   # approve new pictures after a wanted change
```

The shot lists and their sample data are in `hardcoreban-backend/src/test/e2e/client`, the
approved pictures (real client screenshots, cropped) in `src/test/e2e/client-snapshots`, and the
reports in `build/reports/real-client/`. They use port 25673 and display `:98`
(`-Pe2eClientPort`, `-Pe2eClientDisplay=:<n>`).

The steps before a release are in [docs/RELEASE-CHECKLIST.md](docs/RELEASE-CHECKLIST.md).

Without `-PspigotJar` the Spigot tasks build Spigot build 4665 with BuildTools build 201 once
(needs git and network). The Folia jar and BuildTools are pinned to those builds and checked
against their SHA-256, and so is Paper 26.3 (build 273). `-PtestFiles=<spec>` picks a single spec.
The suites keep to HardcoreBan's two port blocks: the servers above to 25540-25559
(`-Pe2eLegacyBlock=<base>` moves them; one port with `-Pe2ePort`, `-Pe2eFoliaPort`,
`-Pe2eSpigotPort`, `-Pe2eFeaturesPort`, `-Pe2eFeaturesFoliaPort`, `-Pe2eFeaturesSpigotPort`,
`-Pe2eHardcorePort` and the matching `...RconPort` properties), the matrix and the proxies to
25670-25689 (`-Pe2eBlock=<base>`). The e2e servers never contact `api.pcx.sh`: their PCX service
client points at a port of the block where the `pcx-service` spec runs a stand-in while it tests
the service commands. CI runs the unit tests only, not the e2e suites (it does compile the specs
against the runner); a run without the repository token (a pull request from a fork, Dependabot)
builds with `-PtestKit=false` (both jars and every unit test, no e2e tasks).

## Support

Found a bug or want a feature? [Open an issue](https://github.com/pcxgg/hardcoreban/issues).

HardcoreBan is free and open source. If it is useful on your server, a donation helps keep it
maintained.

<p align="center">
  <a href="https://donate.pcx.sh"><img src="https://raw.githubusercontent.com/pcxgg/branding/main/hardcoreban/branding/DONATE.png" alt="Support development: donate with PayPal" width="300"></a>
</p>

## Also from PCX

Running a Discord for your server? [Kovu](https://kovu.gg) is our Discord bot and web dashboard for running communities.

## License

MIT; see [LICENSE](LICENSE). The jars also contain third-party libraries under their own licences
(Apache-2.0, MIT and, in the Velocity jar, MariaDB Connector/J under the LGPL-2.1): each jar lists
them in `THIRD-PARTY-NOTICES.txt`, generated by the build from what the jar holds, with the licence
texts in `META-INF/licenses/`. The build fails when a jar would contain GPL code. The source of the
bundled MariaDB Connector/J is attached to every release that ships it.
