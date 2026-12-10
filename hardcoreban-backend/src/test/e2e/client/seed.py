"""Sample data for the real-client tests (e2eClientSmoke, e2eClientVisual; shot lists menus.json and hud.json).

    python3 -I seed.py [--hud] SERVER_DIR HARDCOREBAN_JAR

The screenshot kit runs it (--before-start) on a fresh server folder before the server starts. It
writes SERVER_DIR/plugins/HardcoreBan/config.yml, the jar's own default config with:

- menus.json (no flag): lives and combat logging on, the PCX service off, the boss bar on with a
  7-day grace period (the grace bar shot), and a fresh SQLite database
  SERVER_DIR/plugins/HardcoreBan/bans.db with four active bans: Mira (combat log, 12h), Steve
  (death by lava, 1d), Jonas (staff ban by Alex, 3d, "Griefing the spawn") and Lena (death,
  permanent, after escalation), and 44 more known players whom the page shots ban with /hcb ban,
  and Wren, whom the last shot bans for 1h with a reason long enough to wrap (first in the list);
- hud.json (--hud): lives, combat logging (mobs too), spectator mode, the action bar and the
  boss bar on, the PCX service off, and no database, so the ban list starts empty.

Times left are chosen so that what a picture shows keeps its width for 20 minutes after this
script runs: the menu shows whole minutes, and every time left is half a minute past a whole
minute ("20h 30m", never a change from "21h" to "20h 59m"). The minute digits are masked in the
shot lists. Standard library only.
"""
import hashlib
import re
import sqlite3
import sys
import time
import uuid
import zipfile
from pathlib import Path

PREFIX = "hardcoreban_"

# Banned by the last shot of menus.json with a long reason, for the wrapped-reason tooltip.
LONG_REASON = "Wren"

# Not banned at the start; /hcb ban in menus.json bans them for the page shots.
EXTRA = [
    "Aaron", "Bella", "Caleb", "Dana", "Elias", "Fiona", "Gabriel", "Hanna", "Ivan", "Julia",
    "Kai", "Lara", "Milo", "Nina", "Oskar", "Paula", "Quinn", "Rosa", "Simon", "Tara",
    "Udo", "Vera", "Wim", "Yara", "Zoe", "Anton", "Britta", "Carl", "Dora", "Emil",
    "Frida", "Gustav", "Ines", "Jakob", "Klara", "Leon", "Marta", "Nils", "Olga", "Pia",
    "Rafael", "Sina", "Theo", "Ute",
]

S = 1_000
M = 60 * S
H = 60 * M
D = 24 * H


def offline_uuid(name: str) -> str:
    # Same as Java's UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(UTF_8)).
    digest = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest())
    digest[6] = (digest[6] & 0x0F) | 0x30
    digest[8] = (digest[8] & 0x3F) | 0x80
    return str(uuid.UUID(bytes=bytes(digest)))


def set_key(text: str, path: str, value: str) -> str:
    """Sets the value of `path` (dotted, two spaces per level) in config.yml text: each key is looked
    for after the one before it, so displays.boss-bar.enabled finds the boss bar's own `enabled`."""
    pos = 0
    keys = path.split(".")
    for depth, key in enumerate(keys):
        match = re.compile(r"^" + "  " * depth + re.escape(key) + r":", re.MULTILINE).search(text, pos)
        if not match:
            raise SystemExit(f"config.yml: {path} not found")
        pos = match.start()
    end = text.index("\n", pos)
    line = re.sub(r":(\s.*)?$", ": " + value, text[pos:end], count=1)
    return text[:pos] + line + text[end:]


def write_config(folder: Path, jar: Path, hud: bool) -> None:
    with zipfile.ZipFile(jar) as archive:
        text = archive.read("config.yml").decode("utf-8")
    values = {"lives.enabled": "true", "combat-log.enabled": "true", "service.enabled": "false",
              "displays.boss-bar.enabled": "true"}
    if hud:
        # A 60 s combat tag keeps the boss bar's countdown at two digits ("5Xs") whenever the
        # picture is taken; with the default 15 s a slow machine caught "12s" or "9s", the
        # second moving the whole centred text.
        values.update({"combat-log.include-mobs": "true", "spectator-mode.enabled": "true",
                       "displays.action-bar.enabled": "true", "combat-log.tag-seconds": "60"})
    else:
        values["grace-period"] = '"7d"'
    for path, value in values.items():
        text = set_key(text, path, value)
    (folder / "config.yml").write_text(text, encoding="utf-8")


def ddl() -> list[str]:
    p = PREFIX
    return [
        f"CREATE TABLE {p}schema_version (version INTEGER NOT NULL PRIMARY KEY, applied_at BIGINT NOT NULL)",
        f"CREATE TABLE {p}active_bans (uuid VARCHAR(36) NOT NULL PRIMARY KEY, player_name VARCHAR(36) NOT NULL, "
        "source VARCHAR(16) NOT NULL, mode VARCHAR(16) NOT NULL DEFAULT 'BAN', reason VARCHAR(255), "
        "banned_by VARCHAR(64), ban_level INTEGER NOT NULL DEFAULT 0, created_at BIGINT NOT NULL, expires_at BIGINT)",
        f"CREATE TABLE {p}ban_history (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid VARCHAR(36) NOT NULL, "
        "player_name VARCHAR(36) NOT NULL, source VARCHAR(16) NOT NULL, mode VARCHAR(16) NOT NULL DEFAULT 'BAN', "
        "ban_level INTEGER, reason VARCHAR(255), banned_by VARCHAR(64), banned_at BIGINT NOT NULL, "
        "duration_ms BIGINT, expires_at BIGINT, death_cause VARCHAR(64), world VARCHAR(128), "
        "x DOUBLE, y DOUBLE, z DOUBLE, lifted_at BIGINT, lifted_by VARCHAR(64), lift_reason VARCHAR(255), "
        "lift_type VARCHAR(16))",
        f"CREATE TABLE {p}players (uuid VARCHAR(36) NOT NULL PRIMARY KEY, player_name VARCHAR(36) NOT NULL, "
        "lives INTEGER, lives_updated_at BIGINT, ban_level INTEGER NOT NULL DEFAULT 0, last_death_at BIGINT, "
        "last_death_cause VARCHAR(64), life_started_at BIGINT, longest_survival_ms BIGINT NOT NULL DEFAULT 0, "
        "deaths INTEGER NOT NULL DEFAULT 0, bans INTEGER NOT NULL DEFAULT 0, first_join_at BIGINT, "
        "plugin_spectator INTEGER NOT NULL DEFAULT 0, return_pending INTEGER NOT NULL DEFAULT 0, "
        "show_actionbar INTEGER, show_bossbar INTEGER, updated_at BIGINT NOT NULL DEFAULT 0)",
        f"CREATE TABLE {p}deaths (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid VARCHAR(36) NOT NULL, "
        "player_name VARCHAR(36) NOT NULL, died_at BIGINT NOT NULL, cause VARCHAR(64), category VARCHAR(16), "
        "killer VARCHAR(64), killer_uuid VARCHAR(36), killer_rewarded INTEGER NOT NULL DEFAULT 0, "
        "world VARCHAR(128), x DOUBLE, y DOUBLE, z DOUBLE, lives_left INTEGER, banned INTEGER NOT NULL DEFAULT 0, "
        "combat_log INTEGER NOT NULL DEFAULT 0, survival_ms BIGINT)",
        f"CREATE INDEX {p}active_bans_expires ON {p}active_bans (expires_at)",
        f"CREATE INDEX {p}active_bans_name ON {p}active_bans (player_name)",
        f"CREATE INDEX {p}ban_history_uuid ON {p}ban_history (uuid, banned_at)",
        f"CREATE INDEX {p}ban_history_name ON {p}ban_history (player_name)",
        f"CREATE INDEX {p}players_name ON {p}players (player_name)",
        f"CREATE INDEX {p}deaths_uuid ON {p}deaths (uuid, died_at)",
        f"CREATE INDEX {p}deaths_killer ON {p}deaths (killer_uuid, uuid, died_at)",
    ]


def write_bans(folder: Path) -> None:
    now = int(time.time() * 1000)
    p = PREFIX
    db = sqlite3.connect(folder / "bans.db")
    for statement in ddl():
        db.execute(statement)
    db.execute(f"INSERT INTO {p}schema_version VALUES (1, ?), (2, ?)", (now, now))

    # name, source, reason, banned_by, level, banned ago, length (None = permanent), death cause, world, x y z,
    # lives now (given back with the ban), deaths, first join ago. Times left: Mira 9h 39m 30s,
    # Steve 20h 30m 30s, Jonas 1d 21h 49m 30s (see the docstring).
    bans = [
        ("Mira", "COMBAT_LOG", None, "combat log", 0, 2 * H + 20 * M + 30 * S, 12 * H, "COMBAT_LOG", "world",
         (214, 71, -88), 3, 3, 9 * D),
        ("Steve", "DEATH", None, "death", 1, 3 * H + 29 * M + 30 * S, 1 * D, "LAVA", "world_nether",
         (-112, 38, 405), 3, 4, 20 * D),
        ("Jonas", "ADMIN", "Griefing the spawn", "Alex", 0, 1 * D + 2 * H + 10 * M + 30 * S, 3 * D, None, None,
         None, 3, 1, 15 * D),
        ("Lena", "DEATH", None, "death", 3, 5 * H, None, "FALL", "world", (31, 12, -560), 3, 9, 40 * D),
    ]
    for name, source, reason, by, level, ago, length, cause, world, pos, lives, deaths, joined in bans:
        uid = offline_uuid(name)
        created = now - ago
        expires = None if length is None else created + length
        db.execute(f"INSERT INTO {p}active_bans VALUES (?, ?, ?, 'BAN', ?, ?, ?, ?, ?)",
                   (uid, name, source, reason, by, level, created, expires))
        x, y, z = pos if pos else (None, None, None)
        db.execute(f"INSERT INTO {p}ban_history (uuid, player_name, source, mode, ban_level, reason, banned_by, "
                   "banned_at, duration_ms, expires_at, death_cause, world, x, y, z) "
                   "VALUES (?, ?, ?, 'BAN', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                   (uid, name, source, level, reason, by, created, length, expires,
                    None if source == "ADMIN" else cause, world, x, y, z))
        if source != "ADMIN":
            db.execute(f"INSERT INTO {p}deaths (uuid, player_name, died_at, cause, category, world, x, y, z, "
                       "lives_left, banned, combat_log, survival_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 1, ?, ?)",
                       (uid, name, created, cause, "OTHER" if source == "COMBAT_LOG" else "ENVIRONMENT", world,
                        x, y, z, 1 if source == "COMBAT_LOG" else 0, 2 * D))
        db.execute(f"INSERT INTO {p}players (uuid, player_name, lives, lives_updated_at, ban_level, last_death_at, "
                   "last_death_cause, life_started_at, longest_survival_ms, deaths, bans, first_join_at, "
                   "plugin_spectator, return_pending, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 1, ?)",
                   (uid, name, lives, created, level, None if source == "ADMIN" else created,
                    None if source == "ADMIN" else cause, now - joined, 4 * D, deaths,
                    level + 1 if source != "ADMIN" else 0, now - joined, now))

    # Known players: Alex (the staff member who banned Jonas), the players banned for the page shots
    # and Wren, banned with a long reason by the last shot.
    for i, name in enumerate(["Alex"] + EXTRA + [LONG_REASON]):
        joined = now - (30 - i % 20) * D
        db.execute(f"INSERT INTO {p}players (uuid, player_name, lives, lives_updated_at, life_started_at, "
                   "first_join_at, updated_at) VALUES (?, ?, 3, ?, ?, ?, ?)",
                   (offline_uuid(name), name, joined, joined, joined, now))
    db.commit()
    db.close()


def main() -> None:
    args = sys.argv[1:]
    hud = "--hud" in args
    args = [a for a in args if a != "--hud"]
    if len(args) < 2:
        raise SystemExit(__doc__)
    server_dir, jar = Path(args[0]), Path(args[1])
    folder = server_dir / "plugins" / "HardcoreBan"
    folder.mkdir(parents=True, exist_ok=True)
    for stale in ("bans.db", "bans.db-wal", "bans.db-shm", "pending-writes.bin"):
        (folder / stale).unlink(missing_ok=True)
    write_config(folder, jar, hud)
    if hud:
        print(f"HardcoreBan HUD config in {folder}, no bans")
        return
    write_bans(folder)
    print(f"HardcoreBan sample data in {folder}: 4 bans, {2 + len(EXTRA)} more known players")


if __name__ == "__main__":
    main()
