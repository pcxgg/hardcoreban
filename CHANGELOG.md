# Changelog

All notable changes to HardcoreBan will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [2.1.2] - Unreleased

### Security
- Storage: `ssl: true` encrypted the connection to MySQL or MariaDB but did not check the
  database server's certificate (MariaDB `sslMode=trust`, MySQL `REQUIRED`), so someone able to
  intercept the traffic between the server or proxy and a remote database could pose as the
  database. The new `storage.mysql.ssl-verify` (default `true`, on the backend and the proxy)
  checks the certificate and that it was issued for `storage.mysql.host` (MariaDB `verify-full`,
  MySQL `VERIFY_IDENTITY`). The certificate must come from an authority Java trusts, or your own
  authority is named under `storage.mysql.properties` (`trustCertificateKeyStoreUrl` for MySQL
  Connector/J on Spigot and Paper, `serverSslCert` for the Velocity jar's MariaDB Connector/J).

### Changed
- `config.yml` is updated on first start (backend config-version 4, proxy 3, each with a backup):
  a file with `ssl: true` gets `ssl-verify: false` written, so it keeps connecting as before, and
  the console warns once about what that risks and how to switch it on; any other file gets
  `ssl-verify: true`. `ssl` counts as on in every spelling `config.yml` accepts (`true`, `yes`,
  `on`, quoted or not). The upgrade never switches the check on for a file that had ssl on: a
  file the line cannot be added to (a flow-style `mysql: {...}` section) stays at its old
  config-version, and a file from an older version (such as the `config.last-good.yml` used when
  `config.yml` cannot be read) without `ssl-verify` connects unchecked; both are warned about on
  every start.
- A database refused because its certificate does not verify is explained on the console in plain
  words (what failed, `ssl-verify`, the trust store properties, the documentation at
  docs.pcx.sh), followed by the driver's own text; the fail-closed sentence after a database
  error now starts after a full stop.
- Tested: the property sets of both drivers in unit tests; through MariaDB Connector/J and MySQL
  Connector/J against a throwaway MariaDB with a self-signed certificate (trusted: connected and
  encrypted; no trust store or a name the certificate is not for: refused; `ssl-verify: false`:
  encrypted); and on Velocity 4.3.1 with the Velocity jar against that server, including the
  upgrade of a 2.1.1 proxy config with `ssl: true` (warning shown once, connected).

## [2.1.1] - 2026-12-10

### Fixed
- Velocity jar licensing: 2.1.0 shipped a relocated copy of MySQL Connector/J (GPLv2) inside the
  MIT-licensed jar, with its licence text as the jar's `LICENSE` and without its source. The
  Velocity jar no longer contains any MySQL Connector/J code. It carries MariaDB Connector/J 3.5.11
  instead (LGPL-2.1-or-later), which talks to MySQL and MariaDB servers alike: unmodified, as a
  separate jar inside the plugin jar, copied to `plugins/hardcoreban-velocity/libraries/` and loaded
  on its own at start-up. The console names the driver in use. Its source is attached to the
  release. Nothing changes in `config.yml`; the server jar never contained a driver and is
  unchanged.
- Ban menu (`/hcb gui`): the heads no longer show the game's grey "Dynamic" line above their
  lore (Minecraft 1.21.9 and newer). Menu buttons show only their own name and lore.
- Ban menu: a ban from a death or a combat log no longer reads "Banned by: death" and
  "Reason: -". Its head shows the time left, the length and the source; staff bans keep
  "Banned by" and "Reason". `/hcb check` leaves out the issuer and reason of such a ban too.
- A staff ban without a reason says "none given" (menu, `/hcb check`, kick screen) instead of
  "-", and an unknown issuer says "unknown".
- Ban menu: a long ban reason is wrapped over several lore lines instead of one line as wide as
  the screen (new message `gui-reason-more`). The first line, which also holds "Reason: ", is
  that much shorter, so the lines are about the same width.
- Ban menu: the title of a ban made by UUID for a player the server has never seen shows the
  first part of the UUID instead of being cut off, and the French title is shorter
  ("Ban de <player>") so 16-character names fit.
- Ban menu: a permanent ban shows grey "Permanent ban" panes where the extend and shorten
  buttons are, saying why they are missing, instead of empty slots.
- Ban menu on Spigot 1.21.5 and newer: drawing a menu no longer logs an error ("Unknown item")
  for every button, the game's own tooltip lines (the heads' "Dynamic") are hidden there too, and
  the heads show each player's skin again instead of all the same one.
- Ban menu on Minecraft 1.21.1 to 1.21.4: drawing a menu no longer logs an error with a stack
  trace for every button ("Exception modifying ItemStack"). The game's own tooltip lines are
  hidden with item flags there, as the server has no `tooltip_display` component.
- Ban menu on offline-mode Paper and Folia servers: the head of an offline player no longer makes
  the server ask Mojang for a skin each time the menu is drawn, which never finds one and filled
  the log with "Couldn't look up profile properties" (HTTP 429). The heads look the same.
- Spectator mode with `restore-at: death`: a player whose last death was in a world that is no
  longer loaded is put back at the hardcore spawn, instead of into that world or, once the world
  is gone from memory, an error ("World unloaded") that left them a spectator.

### Added
- Velocity: a JDBC driver jar put in `plugins/hardcoreban-velocity/driver/` (a newer MariaDB
  Connector/J, or MySQL Connector/J) is used instead of the bundled one.
- Both jars contain `THIRD-PARTY-NOTICES.txt`, generated by the build from what the jar holds, with
  every library's licence text in `META-INF/licenses/` and HardcoreBan's own in `META-INF/LICENSE`.
  The build fails when a jar would contain MySQL Connector/J or any GPL-licensed library.

### Changed
- Ban menu: times left are shown in whole minutes, rounded up ("21h" rather than "20h 59m 22s"),
  and in seconds only under a minute. The menu is drawn once and does not count down, so seconds
  in it were out of date as soon as it opened. Chat, kick screens and the boss bars still count
  to the second.
- Ban menu: the extend and shorten buttons say when the ban would end after the click, or that
  it would end at once; the history button says the history is shown in the chat; the empty list
  says which players appear there.
- The combat boss bar reads "In combat: 13s left", like the other boss bars.
- New messages in every language file: `check-banned-auto`, `gui-reason-more`, `gui-ban-lore-auto`,
  `gui-ban-details-auto`, `gui-empty-lore`, `gui-extend-lore`, `gui-shorten-lore`,
  `gui-shorten-ends`, `gui-shorten-ends-lore`, `gui-permanent`, `gui-permanent-lore`,
  `gui-history-lore`, `reason-none` and `by-unknown`. A customised `messages.yml` without them
  uses the built-in English text.

### Tested
- The storage contract (24 tests) through MariaDB Connector/J handed in as a driver, and the test
  kit's contract (8 tests) through the bundled jar loaded by the Velocity plugin's own loader,
  against MySQL 8.4.10 and MariaDB 10.11.14; the MySQL Connector/J path on both as before.
- With the plugwright test kit: the core, feature and `hardcore=true` suites on Paper, Folia and
  Spigot 26.3.
- A real Velocity 4.3.1 with the new jar in front of a lobby and two hardcore servers (Paper and
  Folia 26.3), and with legacy forwarding in front of Spigot and Paper 1.21.4: once on one
  MariaDB 10.11 and once on MySQL 8.4.10, the backends on the servers' MySQL Connector/J and the
  proxy on its bundled MariaDB Connector/J.
- The real Minecraft 26.3 client: every menu and HUD element opens with no kick or error, and
  every picture matches its approved image, including the new one of a wrapped long reason; the
  HUD pictures ten times in a row.

## [2.1.0] - 2026-12-09

### Added
- Update notices: at start-up and every six hours HardcoreBan asks the PCX service
  (`api.pcx.sh`) what is new for it. A newer release, a Minecraft version that needs a newer
  HardcoreBan, a known problem in the running version and announcements from the author are
  logged in the console and shown to players with `hardcoreban.notify` (default op) when they
  join. Nothing about the server is sent, and when the service cannot be reached nothing changes.
- `/hcb changelog`: the recent releases.
- `/hcb language download <code>`: downloads a translation, checks it and saves it as
  `messages_<code>.yml`; `language` then accepts that code. A copy you edited is kept as a backup;
  the plugin's own copy and an unedited download are simply replaced.
- `/hcb report [notes]`: shows an error report (the last error, versions and `config.yml` with
  passwords, addresses and links stripped) and sends it only with `/hcb report confirm`.
- A `service` section in `config.yml` with a switch for each of these (`enabled`, `updates`,
  `announcements`, `compatibility`, `changelog`, `languages`, `reports`), all on by default, and
  the permissions `hardcoreban.notify`, `.changelog`, `.language` and `.report` (default op).
  A command whose switch is off is left out of help and tab completion, and says which switch
  to turn on when it is run. `/hcb reload` applies the switches at once: switching `updates`,
  `announcements` or `compatibility` on asks the service right away, and switching all three off
  stops the six-hourly check.
- MySQL/MariaDB storage uses MariaDB's JDBC driver when a server ships it instead of MySQL's,
  and a server with neither says in the console which drivers were looked for and what to do;
  HardcoreBan then runs as during a database outage (`fail-closed`) instead of a pool error.

### Fixed
- SQLite: starting while another program (a backup, a database tool) has the database file open
  and locked waits for it instead of stopping with "Cannot prepare the database: [SQLITE_BUSY]
  The database file is locked".
- Two servers starting at the same moment on one new database (two backends behind a proxy
  sharing MySQL/MariaDB) both start: the second no longer stops with "Cannot prepare the
  database: Duplicate entry '2' for key 'PRIMARY'".
- Two servers upgrading the same 1.1.x MySQL/MariaDB database at once no longer both import the
  1.1.x bans (one stopped with "Cannot prepare the database: Failed to read auto-increment value
  from storage engine"): the second waits for the first and finds the import done.
- Two servers upgrading the same 1.1.x SQLite file at once no longer both log "Database schema
  migrated from version 1 to 2: imported ... ban(s) from 1.1.x": the one that finds the upgrade
  done by the other reports nothing. (The bans were imported once either way.)
- A new player reaching two servers on one shared database at the same moment no longer logs
  "Could not save player data ... Deadlock found" and leaves the change waiting ten seconds for a
  retry: the save is run again at once.
- `/hcb unban` on a server sharing MySQL/MariaDB with others lifts a ban another server made in
  the last `refresh-interval-seconds` instead of answering "<player> is not banned" and leaving the
  player banned (and kept off the hardcore servers by the Velocity proxy): it reads the ban list
  again before it answers.
- A `pending-writes.bin` that cannot be read (damaged, or written by a newer HardcoreBan) is moved
  to `pending-writes.bin.unreadable-<time>` instead of being overwritten by the next change that
  cannot be saved; the log says where it went.
- An entry under `ranks` that is not a section (`vip: 5`) is reported and ignored at start-up and
  on reload, instead of silently becoming a rank without settings.
- `hardcoreban.admin` includes `hardcoreban.revive.item`, as the README says ("all commands
  below"): a server that takes the item revive away from players no longer takes it from admins.

### Tested
- With the plugwright test kit, every test also failing on any server error that names
  HardcoreBan: the core, feature and `hardcore=true` suites on Paper, Folia and Spigot 26.3, and
  the admin menu (`/hcb gui` and each ban's menu) crawled and matched against a snapshot on all
  three.
- The GUI fuzzer on the admin menus on Paper, Folia and Spigot 26.3: every click a client can
  send, 367 sequences each, no item gained, moved or put into a menu.
- 25 bots for 2 minutes on Paper, Folia and Spigot 26.3 (TPS 20 throughout), and for 30 minutes on
  Paper 26.3 (heap after GC flat).
- The smoke suite (platform detection; a death ban, kick, refusal and unban) on Paper 1.21.1,
  1.21.4, 1.21.11, 26.1.2, 26.2 and 26.3, Folia 1.21.4, 1.21.11, 26.1.2, 26.2 and 26.3, and Spigot
  at the same versions as Paper.
- A real Velocity 4.3.1 in front of a lobby and two hardcore servers (Paper and Folia 26.3) on one
  MariaDB 10.11: the Velocity jar connects and refuses a banned player both hardcore servers until
  the ban is lifted.
- A real Velocity 4.3.1 with legacy forwarding in front of Spigot 1.21.4, a Paper 1.21.4 lobby and
  Paper 1.21.4, on one MariaDB 10.11, with `redirect-server: "lobby"`: a banned player who joins is
  sent to the lobby with the time left, refused both hardcore servers from there, and let through
  once the ban is lifted on the Spigot server.

### Migration
- A 2.0.0 `config.yml` gains the `service` section on first start (`config-version` 3); the
  original is kept as `config.v2-backup.yml` and every other line stays as it was.

## [2.0.0] - 2026-12-07

A rewrite. One backend jar for Spigot, Paper and Folia, a Velocity jar for the proxy, SQLite by
default, and a set of optional features that are off by default, except the statistics commands
and the ban menu, which only add commands and are on.

### Breaking changes
- The backend plugin is renamed from `HardcoreBan-Paper` to `HardcoreBan`. Remove the 1.1.x jar.
  The data folder moves from `plugins/HardcoreBan-Paper` to `plugins/HardcoreBan`; the old
  `config.yml` is copied over on first start and the old folder is left in place.
- Storage defaults to SQLite (`plugins/HardcoreBan/bans.db`). An upgraded 1.1.x config is set to
  `storage.type: mysql` with the old database settings, so existing installs keep their database.
- New schema (`schema_version`, `active_bans`, `ban_history`, `players`, `deaths`, with a
  configurable table prefix, default `hardcoreban_`). The 1.1.x `hardcoreban_bans` table is
  imported on first start and renamed to `hardcoreban_bans_v1_backup`.
- Deaths in the Nether and End of a hardcore world are banned (`worlds.include-dimensions`,
  default `true`).
- `hardcoreban.bypass` defaults to false and is no longer given to operators.
- Removed commands `clearall`, `debug`, `sql` and `directban`, and the permissions
  `hardcoreban.sql`, `.clearall`, `.debug` and `.reset`. `reset` remains as an alias of `unban`.
- The plugin-messaging channel between backend and proxy is gone; both read the shared database.
- Velocity: `hardcore-server` became the list `hardcore-servers`; `/vhardcoreban refresh` became
  `reload` (plus `status`).

### Migration
- A 1.1.x `config.yml` is rewritten in the 2.0 layout; the original is kept as
  `config.1.1.x-backup.yml`, and the console lists every value moved. The 1.1.x `messages:`
  section is moved into `messages.yml`. The Velocity config is upgraded the same way.
- `{time}`-style placeholders in messages still work; the new form is the MiniMessage tag `<time>`.

### Fixed
- Bans longer than about 24.8 days did nothing (integer overflow). Durations are now parsed from
  `30m`, `12h`, `7d`, `1d12h`, `2w` or `permanent`.
- Deaths in the hardcore world's Nether and End were not banned.
- A database error let banned players in, and a failed write lost the ban. Bans are kept in memory
  and in `pending-writes.bin` and retried until saved; `fail-closed` decides what happens while
  the ban list was never read.
- Database queries ran on the main thread, tab completion included. All database work now runs on
  one storage thread against an in-memory ban cache.
- Banned players were kicked after joining; they are now refused at login.
- Staff in spectator mode were forced into survival on join. Only players HardcoreBan put into
  spectator are switched back.
- Online players were never restored when their ban ran out.
- The runtime dependency loader downloaded libraries on every platform and failed offline.
  HikariCP is shaded and relocated; the JDBC drivers are the server's own (shaded into the
  Velocity jar).
- Velocity checked the original server instead of the target server of a connection, and used
  `Title.Times.of`, which Adventure 5 removed.
- A bad `log-level` broke logging; the config is validated once at load and bad values fall back to
  defaults with a console message. A `config.yml` that is not valid YAML no longer switches the
  plugin off: it runs on `config.last-good.yml` (the last config that loaded), or without one on
  the defaults with `fail-closed` on and no database, and says so in the console. The same holds
  for the Velocity plugin.
- MySQL: `useSSL=false` was hard-coded. There are `ssl` and JDBC `properties` options and a small
  pool.
- The death kick ran inside the death event; it now runs on a later tick on the player's scheduler.

### Added
- Anonymous usage metrics through bStats; opt out in `plugins/bStats/config.yml`.
- Folia support (`folia-supported: true`) through a scheduler layer; Paper and Folia use native
  Adventure, Spigot a shaded and relocated adventure-platform-bukkit.
- Commands `ban`, `unban`/`pardon`, `check`, `list`, `history`, `reload` and `info`, with tab
  completion from the cache, and a `messages.yml`.
- Ban history with cause, world, coordinates, length, and who lifted a ban and why.
- Bukkit events: `PlayerHardcoreBanEvent` (cancellable), `PlayerHardcoreUnbanEvent`,
  `PlayerHardcoreReviveEvent`, `PlayerHardcoreLifeLostEvent`.
- With MySQL, ban times use the database server's clock, so backend and proxy hosts need not agree.
- Optional features, each off by default:
  - lives, with lives after a ban, regeneration and a killer reward (`lives`)
  - escalating ban lengths with decay (`escalation`)
  - spectator mode instead of a ban (`spectator-mode`)
  - `/hcb revive` and a revive item, default `NETHER_STAR` (`revive`)
  - PlaceholderAPI placeholders (`%hardcoreban_...%`)
  - Discord webhooks on ban, unban, revive and expiry (`webhooks`)
  - Velocity lobby redirect (`redirect-server`)
  - Floodgate-aware names
  - a grace period for new players, and filters for which deaths count (`grace-period`, `death-causes`)
  - combat logging counted as a death (`combat-log`)
  - action-bar lives counter and countdown boss bars, with `/hcb display` (`displays`)
  - rank-based ban lengths and lives (`ranks`)
  - console command hooks (`command-hooks`)
  - cosmetic lightning and a lives prefix in the player list (`effects`)
  - German, Spanish, French, Italian and Polish messages (`language`), drafted by machine
- `/hcb stats` and `/hcb top` lists (`stats`) and the ban menu `/hcb gui` (`admin-gui`): on by
  default, since they only add commands; each can be switched off.
- New permissions: `hardcoreban.ban`, `.unban`, `.history`, `.lives`, `.revive`, `.revive.item`,
  `.reviveitem`, `.gui`, `.stats`, `.stats.others`, `.top`, `.display`, `.reload`, `.info`,
  `.rank.<name>`.

### Changed
- Built with Gradle instead of Maven. Java 21 bytecode; building needs JDK 25.
- Velocity plugin package renamed to `sh.pcx.hardcoreban.velocity`; its version comes from the
  build.
- Project links moved to https://github.com/pcxgg/hardcoreban.
- Dependencies updated to their latest releases; the Velocity jar now ships MySQL Connector/J 26.10.0.

### Tested
- On real servers with plugwright (SQLite, default config): Paper 26.3, Folia 26.3 and Spigot 26.3
  each pass the same seven cases: death, spectator, kick, refusal at login, admin unban and
  return; expiry; admin ban and kick; a Nether death; bypass; operators not exempt; staff
  spectators left alone.
- On a second Paper 26.3 server, and on Folia 26.3 and Spigot 26.3, with lives and combat logging
  on: losing a life without a ban and the ban at the last life; spectator mode (online, across a
  relog, restored at the end); `/hcb revive`; a combat-log death; the ban menu keeping its items;
  the action-bar lives counter, the spectator boss bar and lives in the player list.
- On a Paper 26.3 server with `hardcore=true` in server.properties: a player kicked on the death
  screen, or whose ban ends there, is back in survival after the respawn.
- Unit and MockBukkit tests only: the other optional features, the Velocity plugin (not run on a
  real proxy), and MySQL (storage tests against a local MariaDB 10.11; no server or proxy was run on
  MySQL). No 1.21.x or 26.1/26.2 server was run.

## [1.1.1] - 2026-01-30

### Added
- **Spigot support** - Plugin now works on Spigot servers (not just Paper)
- Runtime dependency loading - Downloads HikariCP, MySQL Connector, and SLF4J on-demand
- Isolated classloader to prevent dependency conflicts with other plugins

### Changed
- Updated Paper API from 1.21.4 to 1.21.5 (supports 1.21.5+)
- Paper plugin JAR reduced from ~3MB to ~51KB (dependencies downloaded at runtime)
- Refactored plugin architecture to use bootstrap pattern for compatibility

### Technical
- New loader package (`sh.pcx.hardcoreban.loader`) handles dependency management
- SHA-256 checksum verification for all downloaded dependencies
- Dependencies cached in `plugins/HardcoreBan-Paper/libraries/`

## [1.1.0] - 2026-01-30

### Added
- HikariCP connection pooling for improved database performance and reliability
- GitHub Actions workflows for automated nightly and release builds
- Event priorities for proper listener execution order

### Changed
- Updated to Java 21 (required for Paper 1.21.4+)
- Updated MySQL Connector from 8.0.33 to 9.2.0 (new artifact: `com.mysql:mysql-connector-j`)
- Updated HikariCP from 5.0.1 to 6.2.1
- Updated Guava from 32.1.2-jre to 33.4.0-jre
- Updated GSON from 2.10.1 to 2.11.0 (Velocity module)
- Updated maven-compiler-plugin from 3.11.0 to 3.13.0
- Updated maven-shade-plugin from 3.5.0 to 3.6.0

### Removed
- Manual database heartbeat tasks (HikariCP handles connection validation automatically)
- Deprecated JDBC patterns (`Class.forName()` driver loading, `autoReconnect` URL parameter)

### Fixed
- Database connection timeout issues under load
- Connection leak potential with single connection approach

## [1.0.0] - 2025-01-15

### Added
- Initial release
- Paper plugin for hardcore death ban management
- Velocity plugin for proxy-level ban enforcement
- MySQL/MariaDB database storage
- Configurable ban duration (hours or minutes)
- Spectator mode on death option
- MiniMessage support for all messages
- Admin commands for ban management
- Permission system with bypass capability
- Plugin messaging between Paper and Velocity
