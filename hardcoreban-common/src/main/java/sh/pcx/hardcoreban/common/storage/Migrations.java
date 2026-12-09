package sh.pcx.hardcoreban.common.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Versioned schema migrations. The version is kept in {@code <prefix>schema_version}; each
 * {@link Step} brings the schema from {@code version - 1} to {@code version} and records it.
 *
 * <ul>
 *   <li>version 0: empty database</li>
 *   <li>version 1: the unversioned 1.1.x schema, a single {@code hardcoreban_bans} table (found,
 *       never created: step 1 only records the version)</li>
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
 * <p>Every step is written to be re-runnable: MySQL commits DDL implicitly, so a step that dies
 * half-way must be able to start over. Two servers that start together on one database do not
 * migrate it side by side: on MySQL/MariaDB the version check and the steps run under a named
 * lock ({@code GET_LOCK}), so the second waits and then finds the work done; on SQLite each step
 * is a transaction that holds the file's write lock. A server that still records a version
 * another has recorded takes it as done.
 */
public final class Migrations {

    /** The body of a step: plain DDL, or code that moves data. */
    @FunctionalInterface
    public interface Body {
        void apply(Connection connection, SqlDialect dialect, String prefix) throws SQLException;
    }

    /**
     * One schema version.
     *
     * @param version     the version this step creates; steps are numbered 1, 2, 3, ...
     * @param description what it changes
     */
    public record Step(int version, String description, Body body) {
    }

    /** The 1.1.x table; never prefixed, 1.1.x had no prefix option. */
    public static final String LEGACY_TABLE = "hardcoreban_bans";
    public static final String LEGACY_BACKUP_TABLE = "hardcoreban_bans_v1_backup";

    /** The schema this build reads and writes, oldest step first. Never edit a shipped step. */
    public static final List<Step> STEPS = List.of(
            new Step(1, "the 1.1.x table (found, never created)", (connection, dialect, prefix) -> {
            }),
            new Step(2, "the 2.0 tables, with the 1.1.x bans imported", Migrations::toVersion2));

    /** Schema version this build reads and writes. */
    public static final int CURRENT_VERSION = STEPS.size();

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

    /** {@link #migrate(Connection, SqlDialect, String, List, long)} with {@link #STEPS}. */
    public static Result migrate(Connection connection, SqlDialect dialect, String prefix, long now)
            throws SQLException {
        return migrate(connection, dialect, prefix, STEPS, now);
    }

    /**
     * Applies every step above the database's version, in order.
     *
     * @param now storage-clock time, recorded as the time each step was applied
     * @throws SQLException on failure (steps already applied stay applied), or if the database
     *                      was written by a newer version
     */
    public static Result migrate(Connection connection, SqlDialect dialect, String prefix, List<Step> steps,
                                 long now) throws SQLException {
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).version() != i + 1) {
                throw new IllegalStateException("schema step " + (i + 1) + " is numbered " + steps.get(i).version());
            }
        }
        if (dialect != SqlDialect.MYSQL) {
            // SQLite: each step is one transaction that takes the file's write lock at BEGIN; a
            // second server waits for it, then finds the 1.1.x table renamed and the version taken.
            return migrateLocked(connection, dialect, prefix, steps, now);
        }
        // MySQL commits DDL on its own, so a step cannot be one transaction. Two servers upgrading
        // one database at once would both import the 1.1.x rows (or fail half-way): the check and
        // the steps run under a lock the database server holds for this connection.
        lock(connection);
        Result result;
        try {
            result = migrateLocked(connection, dialect, prefix, steps, now);
        } catch (SQLException | RuntimeException e) {
            try {
                unlock(connection);
            } catch (SQLException unlockError) {
                // A connection that is gone has given up its lock with it.
                e.addSuppressed(unlockError);
            }
            throw e;
        }
        unlock(connection);
        return result;
    }

    /** How long a server waits for another one that is migrating the same database. */
    static final int LOCK_TIMEOUT_SECONDS = 60;

    /**
     * The named lock for this database: GET_LOCK names are server-wide, so the database's name is
     * part of it. The 1.1.x table has no prefix, so neither does the lock.
     */
    private static final String LOCK_NAME = "CONCAT('hardcoreban.migrate.', MD5(DATABASE()))";

    private static void lock(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(" + LOCK_NAME + ", ?)")) {
            statement.setInt(1, LOCK_TIMEOUT_SECONDS);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || rows.getInt(1) != 1) {
                    throw new SQLException("Another server has been preparing this database for more than "
                            + LOCK_TIMEOUT_SECONDS + " seconds; trying again later");
                }
            }
        }
    }

    private static void unlock(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeQuery("SELECT RELEASE_LOCK(" + LOCK_NAME + ")").close();
        }
    }

    private static Result migrateLocked(Connection connection, SqlDialect dialect, String prefix, List<Step> steps,
                                        long now) throws SQLException {
        int target = steps.size();
        String versionTable = prefix + "schema_version";
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS " + versionTable + " ("
                    + "version INTEGER NOT NULL PRIMARY KEY, "
                    + "applied_at BIGINT NOT NULL)" + tableOptions(dialect));
        }
        int from = currentVersion(connection, prefix);
        if (from > target) {
            throw new SQLException("Database schema version " + from + " is newer than this version of "
                    + "HardcoreBan understands (" + target + "); update the plugin");
        }
        // The version this server migrated from: steps another server applied after the version
        // was read above are not this server's to report (nor its 1.1.x import).
        int migratedFrom = from;
        boolean appliedAny = false;
        for (Step step : steps.subList(from, target)) {
            boolean applied;
            try {
                applied = apply(connection, dialect, versionTable, prefix, step, now);
            } catch (SQLException e) {
                // Two servers starting on one empty database both run the step; the one that
                // records it second fails on the duplicate version. The step is done either way.
                if (currentVersion(connection, prefix) < step.version()) {
                    throw e;
                }
                applied = false;
            }
            if (applied) {
                appliedAny = true;
            } else if (!appliedAny) {
                migratedFrom = step.version();
            }
        }
        from = migratedFrom;
        int importedActive = 0;
        int importedHistory = 0;
        if (from == 1 && target >= 2) {
            importedActive = countLegacy(connection, prefix + "active_bans");
            importedHistory = countLegacy(connection, prefix + "ban_history");
        }
        return new Result(from, target, importedActive, importedHistory);
    }

    /** Applies one step; false when another server already had (SQLite, read under the lock). */
    private static boolean apply(Connection connection, SqlDialect dialect, String versionTable, String prefix,
                                 Step step, long now) throws SQLException {
        if (dialect == SqlDialect.MYSQL) {
            // DDL commits on its own in MySQL; the step is written to be re-runnable instead.
            step.body().apply(connection, dialect, prefix);
            record(connection, versionTable, step.version(), now);
            return true;
        }
        boolean autoCommit = connection.getAutoCommit();
        // BEGIN IMMEDIATE (DataSources): the file's write lock is held from here, so the version
        // read next is the one this step would be recorded over. Another server that started at
        // the same time may have applied the step since this one first read the version.
        connection.setAutoCommit(false);
        try {
            if (currentVersion(connection, prefix) >= step.version()) {
                connection.rollback();
                return false;
            }
            step.body().apply(connection, dialect, prefix);
            record(connection, versionTable, step.version(), now);
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void record(Connection connection, String versionTable, int version, long now)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO " + versionTable + " (version, applied_at) VALUES (?, ?)")) {
            insert.setInt(1, version);
            insert.setLong(2, now);
            insert.executeUpdate();
        }
    }

    private static int countLegacy(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE source = 'LEGACY'")) {
            return rows.next() ? rows.getInt(1) : 0;
        }
    }

    private static String tableOptions(SqlDialect dialect) {
        return dialect == SqlDialect.MYSQL ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : "";
    }

    /**
     * The storage clock: the database server's for MySQL/MariaDB, this machine's for a SQLite
     * file. 1.1.x rows are active or expired by it.
     */
    static long clock(Connection connection, SqlDialect dialect) throws SQLException {
        if (dialect != SqlDialect.MYSQL) {
            return System.currentTimeMillis();
        }
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000)")) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static void toVersion2(Connection connection, SqlDialect dialect, String prefix)
            throws SQLException {
        String active = prefix + "active_bans";
        String history = prefix + "ban_history";
        String players = prefix + "players";

        try (Statement statement = connection.createStatement()) {
            for (String ddl : version2Ddl(dialect, prefix)) {
                statement.execute(ddl);
            }
        }

        if (tableExists(connection, LEGACY_TABLE)) {
            importLegacy(connection, active, history, players, clock(connection, dialect));
            try (Statement statement = connection.createStatement()) {
                if (tableExists(connection, LEGACY_BACKUP_TABLE)) {
                    // A previous run got this far and 1.1.x was started again afterwards.
                    statement.execute("DROP TABLE " + LEGACY_BACKUP_TABLE);
                }
                statement.execute("ALTER TABLE " + LEGACY_TABLE + " RENAME TO " + LEGACY_BACKUP_TABLE);
            }
        }
    }

    /**
     * Copies 1.1.x rows: every row becomes a history entry (source LEGACY); rows that have not
     * expired also become active bans. Runs in one transaction (the step's own on SQLite) and
     * skips rows already copied.
     */
    private static void importLegacy(Connection connection, String active, String history,
                                     String players, long now)
            throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        if (!autoCommit) {
            copyLegacy(connection, active, history, players, now);
            return;
        }
        connection.setAutoCommit(false);
        try {
            copyLegacy(connection, active, history, players, now);
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private static void copyLegacy(Connection connection, String active, String history, String players, long now)
            throws SQLException {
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
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO " + active
                        + " (uuid, player_name, source, mode, reason, banned_by, created_at, expires_at)"
                        + " SELECT l.uuid, COALESCE(l.player_name, l.uuid), 'LEGACY', 'BAN', l.reason, l.banned_by,"
                        + " COALESCE(l.banned_at, 0), l.expiry"
                        + " FROM " + LEGACY_TABLE + " l"
                        + " WHERE (l.expiry IS NULL OR l.expiry > ?)"
                        + " AND NOT EXISTS (SELECT 1 FROM " + active + " a WHERE a.uuid = l.uuid)")) {
            statement.setLong(1, now);
            statement.executeUpdate();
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
