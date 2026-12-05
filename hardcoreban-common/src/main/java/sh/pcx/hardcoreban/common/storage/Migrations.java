package sh.pcx.hardcoreban.common.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Versioned schema migrations.
 *
 * <ul>
 *   <li>version 0: empty database</li>
 *   <li>version 1: the unversioned 1.1.x schema, a single {@code hardcoreban_bans} table</li>
 *   <li>version 2: {@code <prefix>schema_version}, {@code <prefix>active_bans},
 *       {@code <prefix>ban_history}, {@code <prefix>players} (lives, ban level, counters) and
 *       {@code <prefix>deaths} (every counted death); 1.1.x rows imported, old table kept as
 *       {@code hardcoreban_bans_v1_backup}</li>
 * </ul>
 *
 * <p>Version 2 already holds the columns every 2.0 feature needs (lives and regeneration,
 * escalation level and decay, spectator-mode bans, revives, statistics and top lists, grace
 * period, combat logging, display preferences, killer rewards, return hooks), so enabling a
 * feature later never needs another migration.
 *
 * Every step is written to be re-runnable: MySQL commits DDL implicitly, so a step that dies
 * half-way must be able to start over.
 */
public final class Migrations {

    /** Schema version this build reads and writes. */
    public static final int CURRENT_VERSION = 2;

    /** The 1.1.x table; never prefixed, 1.1.x had no prefix option. */
    public static final String LEGACY_TABLE = "hardcoreban_bans";
    public static final String LEGACY_BACKUP_TABLE = "hardcoreban_bans_v1_backup";

    private Migrations() {
    }

    /** What {@link #migrate} did, for the startup log. */
    public record Result(int fromVersion, int toVersion, int importedActive, int importedHistory) {
        public boolean changed() {
            return fromVersion != toVersion;
        }
    }

    /** The version recorded in the database: 0 for empty, 1 for an unversioned 1.1.x schema. */
    public static int currentVersion(Connection connection, String prefix) throws SQLException {
        String versionTable = prefix + "schema_version";
        if (tableExists(connection, versionTable)) {
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT MAX(version) FROM " + versionTable)) {
                if (rows.next()) {
                    int version = rows.getInt(1);
                    if (!rows.wasNull()) {
                        return version;
                    }
                }
            }
        }
        return tableExists(connection, LEGACY_TABLE) ? 1 : 0;
    }

    /**
     * Brings the schema to {@link #CURRENT_VERSION}.
     *
     * @param now storage-clock time, used to tell active from expired 1.1.x rows
     * @throws SQLException on failure, or if the database was written by a newer version
     */
    public static Result migrate(Connection connection, SqlDialect dialect, String prefix, long now)
            throws SQLException {
        int from = currentVersion(connection, prefix);
        if (from > CURRENT_VERSION) {
            throw new SQLException("Database schema version " + from + " is newer than this version of "
                    + "HardcoreBan understands (" + CURRENT_VERSION + "); update the plugin");
        }
        int importedActive = 0;
        int importedHistory = 0;
        if (from < 2) {
            int[] imported = toVersion2(connection, dialect, prefix, now);
            importedActive = imported[0];
            importedHistory = imported[1];
        }
        return new Result(from, CURRENT_VERSION, importedActive, importedHistory);
    }

    private static int[] toVersion2(Connection connection, SqlDialect dialect, String prefix, long now)
            throws SQLException {
        String version = prefix + "schema_version";
        String active = prefix + "active_bans";
        String history = prefix + "ban_history";
        String players = prefix + "players";

        try (Statement statement = connection.createStatement()) {
            for (String ddl : version2Ddl(dialect, prefix)) {
                statement.execute(ddl);
            }
        }

        int[] imported = {0, 0};
        if (tableExists(connection, LEGACY_TABLE)) {
            imported = importLegacy(connection, active, history, players, now);
            try (Statement statement = connection.createStatement()) {
                if (tableExists(connection, LEGACY_BACKUP_TABLE)) {
                    // A previous run got this far and 1.1.x was started again afterwards.
                    statement.execute("DROP TABLE " + LEGACY_BACKUP_TABLE);
                }
                statement.execute("ALTER TABLE " + LEGACY_TABLE + " RENAME TO " + LEGACY_BACKUP_TABLE);
            }
        }

        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO " + version + " (version, applied_at) VALUES (?, ?)")) {
            insert.setInt(1, 2);
            insert.setLong(2, now);
            insert.executeUpdate();
        }
        return imported;
    }

    /**
     * Copies 1.1.x rows: every row becomes a history entry (source LEGACY); rows that have not
     * expired also become active bans. Runs in one transaction and skips rows already copied.
     */
    private static int[] importLegacy(Connection connection, String active, String history,
                                      String players, long now)
            throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int historyRows;
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO " + history
                            + " (uuid, player_name, source, mode, reason, banned_by, banned_at, duration_ms,"
                            + " expires_at, lifted_at, lift_type)"
                            + " SELECT l.uuid, COALESCE(l.player_name, l.uuid), 'LEGACY', 'BAN', l.reason, l.banned_by,"
                            + " COALESCE(l.banned_at, 0),"
                            + " CASE WHEN l.expiry IS NULL THEN NULL ELSE l.expiry - COALESCE(l.banned_at, 0) END,"
                            + " l.expiry,"
                            + " CASE WHEN l.expiry IS NOT NULL AND l.expiry <= ? THEN l.expiry ELSE NULL END,"
                            + " CASE WHEN l.expiry IS NOT NULL AND l.expiry <= ? THEN 'EXPIRED' ELSE NULL END"
                            + " FROM " + LEGACY_TABLE + " l"
                            + " WHERE NOT EXISTS (SELECT 1 FROM " + history + " h WHERE h.uuid = l.uuid"
                            + " AND h.banned_at = COALESCE(l.banned_at, 0) AND h.source = 'LEGACY')")) {
                statement.setLong(1, now);
                statement.setLong(2, now);
                historyRows = statement.executeUpdate();
            }
            int activeRows;
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO " + active
                            + " (uuid, player_name, source, mode, reason, banned_by, created_at, expires_at)"
                            + " SELECT l.uuid, COALESCE(l.player_name, l.uuid), 'LEGACY', 'BAN', l.reason, l.banned_by,"
                            + " COALESCE(l.banned_at, 0), l.expiry"
                            + " FROM " + LEGACY_TABLE + " l"
                            + " WHERE (l.expiry IS NULL OR l.expiry > ?)"
                            + " AND NOT EXISTS (SELECT 1 FROM " + active + " a WHERE a.uuid = l.uuid)")) {
                statement.setLong(1, now);
                activeRows = statement.executeUpdate();
            }
            // Seed the per-player counters so top lists know about pre-2.0 bans. 1.1.x put every
            // banned player into spectator and reset any spectator in the hardcore world on join;
            // 2.0 only resets players it put there itself, so mark these as such or they would
            // stay in spectator after the upgrade. (The flag only resets a player who is still
            // in spectator mode when they return.)
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO " + players
                        + " (uuid, player_name, bans, plugin_spectator, updated_at)"
                        + " SELECT l.uuid, COALESCE(l.player_name, l.uuid), 1, 1, COALESCE(l.banned_at, 0)"
                        + " FROM " + LEGACY_TABLE + " l"
                        + " WHERE NOT EXISTS (SELECT 1 FROM " + players + " p WHERE p.uuid = l.uuid)");
            }
            connection.commit();
            return new int[] {activeRows, historyRows};
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    static List<String> version2Ddl(SqlDialect dialect, String prefix) {
        String version = prefix + "schema_version";
        String active = prefix + "active_bans";
        String history = prefix + "ban_history";
        String players = prefix + "players";
        String deaths = prefix + "deaths";
        boolean mysql = dialect == SqlDialect.MYSQL;
        String suffix = mysql ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : "";
        String autoId = mysql ? "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, "
                              : "id INTEGER PRIMARY KEY AUTOINCREMENT, ";
        // player_name is VARCHAR(36): room for a UUID fallback and for Floodgate-prefixed
        // Bedrock names.
        List<String> ddl = new ArrayList<>();

        ddl.add("CREATE TABLE IF NOT EXISTS " + version + " ("
                + "version INTEGER NOT NULL PRIMARY KEY, "
                + "applied_at BIGINT NOT NULL)" + suffix);

        // One row per currently banned player. This is the table the enforcement path reads;
        // expires_at NULL means permanent. mode is BAN (kept out) or SPECTATOR (online as a
        // spectator until the timer ends; the proxy lets those through).
        ddl.add("CREATE TABLE IF NOT EXISTS " + active + " ("
                + "uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
                + "player_name VARCHAR(36) NOT NULL, "
                + "source VARCHAR(16) NOT NULL, "
                + "mode VARCHAR(16) NOT NULL DEFAULT 'BAN', "
                + "reason VARCHAR(255), "
                + "banned_by VARCHAR(64), "
                + "ban_level INTEGER NOT NULL DEFAULT 0, "
                + "created_at BIGINT NOT NULL, "
                + "expires_at BIGINT"
                + (mysql ? ", KEY " + active + "_expires (expires_at), KEY " + active + "_name (player_name)" : "")
                + ")" + suffix);

        // Append-only record of every ban ever issued, and how it ended.
        ddl.add("CREATE TABLE IF NOT EXISTS " + history + " ("
                + autoId
                + "uuid VARCHAR(36) NOT NULL, "
                + "player_name VARCHAR(36) NOT NULL, "
                + "source VARCHAR(16) NOT NULL, "
                + "mode VARCHAR(16) NOT NULL DEFAULT 'BAN', "
                + "ban_level INTEGER, "
                + "reason VARCHAR(255), "
                + "banned_by VARCHAR(64), "
                + "banned_at BIGINT NOT NULL, "
                + "duration_ms BIGINT, "
                + "expires_at BIGINT, "
                + "death_cause VARCHAR(64), "
                + "world VARCHAR(128), "
                + "x DOUBLE, y DOUBLE, z DOUBLE, "
                + "lifted_at BIGINT, "
                + "lifted_by VARCHAR(64), "
                + "lift_reason VARCHAR(255), "
                + "lift_type VARCHAR(16)"
                + (mysql ? ", KEY " + history + "_uuid (uuid, banned_at), KEY " + history + "_name (player_name)" : "")
                + ")" + suffix);

        // Per-player state: lives, escalation level and the counters behind stats/top lists.
        // lives NULL means "never touched": the configured starting lives apply.
        ddl.add("CREATE TABLE IF NOT EXISTS " + players + " ("
                + "uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
                + "player_name VARCHAR(36) NOT NULL, "
                + "lives INTEGER, "
                + "lives_updated_at BIGINT, "
                + "ban_level INTEGER NOT NULL DEFAULT 0, "
                + "last_death_at BIGINT, "
                + "last_death_cause VARCHAR(64), "
                + "life_started_at BIGINT, "
                + "longest_survival_ms BIGINT NOT NULL DEFAULT 0, "
                + "deaths INTEGER NOT NULL DEFAULT 0, "
                + "bans INTEGER NOT NULL DEFAULT 0, "
                + "first_join_at BIGINT, "
                // 1 while this plugin holds the player in spectator mode; only those are reset.
                + "plugin_spectator INTEGER NOT NULL DEFAULT 0, "
                // 1 from the end of a ban until the player's next join (return command hook).
                + "return_pending INTEGER NOT NULL DEFAULT 0, "
                // Display toggles; NULL means the configured default.
                + "show_actionbar INTEGER, "
                + "show_bossbar INTEGER, "
                + "updated_at BIGINT NOT NULL DEFAULT 0"
                + (mysql ? ", KEY " + players + "_name (player_name)" : "")
                + ")" + suffix);

        // Every death that counted as a hardcore death, whether or not it led to a ban.
        ddl.add("CREATE TABLE IF NOT EXISTS " + deaths + " ("
                + autoId
                + "uuid VARCHAR(36) NOT NULL, "
                + "player_name VARCHAR(36) NOT NULL, "
                + "died_at BIGINT NOT NULL, "
                + "cause VARCHAR(64), "
                + "category VARCHAR(16), "
                + "killer VARCHAR(64), "
                + "killer_uuid VARCHAR(36), "
                + "killer_rewarded INTEGER NOT NULL DEFAULT 0, "
                + "world VARCHAR(128), "
                + "x DOUBLE, y DOUBLE, z DOUBLE, "
                + "lives_left INTEGER, "
                + "banned INTEGER NOT NULL DEFAULT 0, "
                + "combat_log INTEGER NOT NULL DEFAULT 0, "
                + "survival_ms BIGINT"
                + (mysql ? ", KEY " + deaths + "_uuid (uuid, died_at), KEY " + deaths
                        + "_killer (killer_uuid, uuid, died_at)" : "")
                + ")" + suffix);

        if (!mysql) {
            ddl.add("CREATE INDEX IF NOT EXISTS " + active + "_expires ON " + active + " (expires_at)");
            ddl.add("CREATE INDEX IF NOT EXISTS " + active + "_name ON " + active + " (player_name)");
            ddl.add("CREATE INDEX IF NOT EXISTS " + history + "_uuid ON " + history + " (uuid, banned_at)");
            ddl.add("CREATE INDEX IF NOT EXISTS " + history + "_name ON " + history + " (player_name)");
            ddl.add("CREATE INDEX IF NOT EXISTS " + players + "_name ON " + players + " (player_name)");
            ddl.add("CREATE INDEX IF NOT EXISTS " + deaths + "_uuid ON " + deaths + " (uuid, died_at)");
            ddl.add("CREATE INDEX IF NOT EXISTS " + deaths + "_killer ON " + deaths
                    + " (killer_uuid, uuid, died_at)");
        }
        return ddl;
    }

    /** Portable existence probe; table names here never come from user input unvalidated. */
    static boolean tableExists(Connection connection, String table) {
        try (Statement statement = connection.createStatement()) {
            statement.executeQuery("SELECT 1 FROM " + table + " WHERE 1 = 0").close();
            return true;
        } catch (SQLException e) {
            return false;
        }
    }
}
