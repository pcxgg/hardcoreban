package sh.pcx.hardcoreban.common.storage;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathInfo;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.KnownPlayer;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;

/**
 * {@link BanStorage} on SQLite or MySQL/MariaDB through a small HikariCP pool. The SQL is
 * kept portable; the dialect only matters for DDL and for reading the server clock.
 */
public final class SqlBanStorage implements BanStorage {

    private final StorageSettings settings;
    private final Path dataFolder;
    private final SqlDialect dialect;
    private final boolean readOnly;
    private final Consumer<String> info;
    private final Driver driver;
    private final String active;
    private final String history;
    private final String players;
    private final String deaths;

    private volatile HikariDataSource dataSource;

    /**
     * @param readOnly never create or migrate tables; {@link #init} fails with
     *                 {@link SchemaNotReadyException} until a writer has done so
     * @param info     receives one-line progress messages (migration results)
     */
    public SqlBanStorage(StorageSettings settings, Path dataFolder, boolean readOnly, Consumer<String> info) {
        this(settings, dataFolder, readOnly, info, null);
    }

    /**
     * @param driver the MySQL/MariaDB driver to use, loaded by the caller (the Velocity plugin's
     *               bundled one); null uses the server's, found by name
     */
    public SqlBanStorage(StorageSettings settings, Path dataFolder, boolean readOnly, Consumer<String> info,
                         Driver driver) {
        this.settings = settings;
        this.driver = driver;
        this.dataFolder = dataFolder;
        this.dialect = DataSources.dialect(settings);
        this.readOnly = readOnly;
        this.info = info;
        this.active = settings.table("active_bans");
        this.history = settings.table("ban_history");
        this.players = settings.table("players");
        this.deaths = settings.table("deaths");
    }

    @Override
    public synchronized void init() throws StorageException {
        close();
        HikariDataSource created = DataSources.create(settings, dataFolder, "HardcoreBan", driver);
        try (Connection connection = created.getConnection()) {
            if (readOnly) {
                int version = Migrations.currentVersion(connection, settings.tablePrefix());
                if (version < Migrations.CURRENT_VERSION) {
                    throw new SchemaNotReadyException(version == 0
                            ? "the database has no HardcoreBan tables with prefix '" + settings.tablePrefix() + "'"
                            : "the database still has the 1.1.x schema");
                }
                if (version > Migrations.CURRENT_VERSION) {
                    throw new SchemaNotReadyException("the database schema (version " + version
                            + ") is newer than this plugin understands; update it");
                }
            } else {
                Migrations.Result result = Migrations.migrate(connection, dialect, settings.tablePrefix(),
                        clock(connection));
                if (result.changed()) {
                    info.accept("Database schema migrated from version " + result.fromVersion() + " to "
                            + result.toVersion()
                            + (result.fromVersion() == 1
                            ? ": imported " + result.importedHistory() + " ban(s) from 1.1.x, "
                            + result.importedActive() + " still active; the old table was kept as "
                            + Migrations.LEGACY_BACKUP_TABLE
                            : ""));
                }
            }
        } catch (SQLException e) {
            created.close();
            throw new StorageException("Cannot prepare the database: " + DataSources.rootMessage(e), e);
        } catch (StorageException e) {
            created.close();
            throw e;
        }
        dataSource = created;
    }

    private Connection connection() throws SQLException {
        HikariDataSource source = dataSource;
        if (source == null || source.isClosed()) {
            throw new SQLException("storage is not connected");
        }
        return source.getConnection();
    }

    private long clock(Connection connection) throws SQLException {
        if (dialect != SqlDialect.MYSQL) {
            return System.currentTimeMillis();
        }
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000)")) {
            rows.next();
            return rows.getLong(1);
        }
    }

    @Override
    public long currentTimeMillis() throws StorageException {
        try (Connection connection = connection()) {
            return clock(connection);
        } catch (SQLException e) {
            throw failure("read the database clock", e);
        }
    }

    @Override
    public List<Ban> loadActiveBans() throws StorageException {
        List<Ban> bans = new ArrayList<>();
        try (Connection connection = connection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(
                     "SELECT uuid, player_name, source, mode, ban_level, reason, banned_by, created_at, expires_at FROM "
                             + active)) {
            while (rows.next()) {
                UUID uuid = uuid(rows.getString("uuid"));
                if (uuid == null) {
                    continue;
                }
                long expires = rows.getLong("expires_at");
                if (rows.wasNull()) {
                    expires = Ban.PERMANENT;
                }
                bans.add(new Ban(uuid, rows.getString("player_name"), rows.getLong("created_at"), expires,
                        BanSource.parse(rows.getString("source")), BanMode.parse(rows.getString("mode")),
                        rows.getInt("ban_level"), rows.getString("reason"), rows.getString("banned_by"), null));
            }
        } catch (SQLException e) {
            throw failure("load active bans", e);
        }
        return bans;
    }

    @Override
    public void insertBan(Ban ban) throws StorageException {
        String uuid = ban.uuid().toString();
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                boolean recorded;
                try (PreparedStatement exists = connection.prepareStatement(
                        "SELECT 1 FROM " + history + " WHERE uuid = ? AND banned_at = ?")) {
                    exists.setString(1, uuid);
                    exists.setLong(2, ban.createdAt());
                    try (ResultSet rows = exists.executeQuery()) {
                        recorded = rows.next();
                    }
                }
                if (!recorded) {
                    try (PreparedStatement replace = connection.prepareStatement(
                            "UPDATE " + history + " SET lifted_at = ?, lift_type = ? "
                                    + "WHERE uuid = ? AND lifted_at IS NULL")) {
                        replace.setLong(1, ban.createdAt());
                        replace.setString(2, LiftType.REPLACED.name());
                        replace.setString(3, uuid);
                        replace.executeUpdate();
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO " + history + " (uuid, player_name, source, mode, ban_level, reason,"
                                    + " banned_by, banned_at, duration_ms, expires_at, death_cause, world, x, y, z)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        insert.setString(1, uuid);
                        insert.setString(2, clip(ban.name(), 36));
                        insert.setString(3, ban.source().name());
                        insert.setString(4, ban.mode().name());
                        insert.setInt(5, ban.banLevel());
                        insert.setString(6, clip(ban.reason(), 255));
                        insert.setString(7, clip(ban.bannedBy(), 64));
                        insert.setLong(8, ban.createdAt());
                        setNullableLong(insert, 9, ban.isPermanent() ? null : ban.durationMillis());
                        setNullableLong(insert, 10, ban.isPermanent() ? null : ban.expiresAt());
                        setDeath(insert, 11, ban.death());
                        insert.executeUpdate();
                    }
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM " + active + " WHERE uuid = ?")) {
                    delete.setString(1, uuid);
                    delete.executeUpdate();
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO " + active + " (uuid, player_name, source, mode, ban_level, reason, banned_by,"
                                + " created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    insert.setString(1, uuid);
                    insert.setString(2, clip(ban.name(), 36));
                    insert.setString(3, ban.source().name());
                    insert.setString(4, ban.mode().name());
                    insert.setInt(5, ban.banLevel());
                    insert.setString(6, clip(ban.reason(), 255));
                    insert.setString(7, clip(ban.bannedBy(), 64));
                    insert.setLong(8, ban.createdAt());
                    setNullableLong(insert, 9, ban.isPermanent() ? null : ban.expiresAt());
                    insert.executeUpdate();
                }
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw failure("save the ban of " + ban.name(), e);
        }
    }

    @Override
    public void liftBan(Ban ban, LiftType type, long liftedAt, String liftedBy, String reason)
            throws StorageException {
        String uuid = ban.uuid().toString();
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + history + " SET lifted_at = ?, lifted_by = ?, lift_reason = ?, lift_type = ? "
                                + "WHERE uuid = ? AND banned_at = ? AND lifted_at IS NULL")) {
                    update.setLong(1, liftedAt);
                    update.setString(2, clip(liftedBy, 64));
                    update.setString(3, clip(reason, 255));
                    update.setString(4, type.name());
                    update.setString(5, uuid);
                    update.setLong(6, ban.createdAt());
                    update.executeUpdate();
                }
                try (PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM " + active + " WHERE uuid = ? AND created_at = ?")) {
                    delete.setString(1, uuid);
                    delete.setLong(2, ban.createdAt());
                    delete.executeUpdate();
                }
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw failure("lift the ban of " + ban.name(), e);
        }
    }

    @Override
    public void updateExpiry(Ban ban, long newExpiresAt) throws StorageException {
        String uuid = ban.uuid().toString();
        Long expires = newExpiresAt == Ban.PERMANENT ? null : newExpiresAt;
        Long duration = expires == null ? null : Math.max(0, newExpiresAt - ban.createdAt());
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + active + " SET expires_at = ? WHERE uuid = ? AND created_at = ?")) {
                    setNullableLong(update, 1, expires);
                    update.setString(2, uuid);
                    update.setLong(3, ban.createdAt());
                    update.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + history + " SET expires_at = ?, duration_ms = ? "
                                + "WHERE uuid = ? AND banned_at = ? AND lifted_at IS NULL")) {
                    setNullableLong(update, 1, expires);
                    setNullableLong(update, 2, duration);
                    update.setString(3, uuid);
                    update.setLong(4, ban.createdAt());
                    update.executeUpdate();
                }
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw failure("change the ban of " + ban.name(), e);
        }
    }

    @Override
    public List<HistoryEntry> history(UUID uuid, int limit) throws StorageException {
        List<HistoryEntry> entries = new ArrayList<>();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT * FROM " + history + " WHERE uuid = ? ORDER BY banned_at DESC, id DESC LIMIT ?")) {
            statement.setString(1, uuid.toString());
            statement.setInt(2, Math.max(1, limit));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    long expires = rows.getLong("expires_at");
                    if (rows.wasNull()) {
                        expires = Ban.PERMANENT;
                    }
                    String cause = rows.getString("death_cause");
                    String world = rows.getString("world");
                    DeathInfo death = cause == null && world == null ? null
                            : new DeathInfo(cause, world, rows.getDouble("x"), rows.getDouble("y"), rows.getDouble("z"));
                    Ban ban = new Ban(uuid, rows.getString("player_name"), rows.getLong("banned_at"), expires,
                            BanSource.parse(rows.getString("source")), BanMode.parse(rows.getString("mode")),
                            rows.getInt("ban_level"), rows.getString("reason"), rows.getString("banned_by"), death);
                    long liftedAt = rows.getLong("lifted_at");
                    boolean open = rows.wasNull();
                    entries.add(new HistoryEntry(rows.getLong("id"), ban, open ? null : liftedAt,
                            rows.getString("lifted_by"), rows.getString("lift_reason"),
                            open ? null : LiftType.parse(rows.getString("lift_type"))));
                }
            }
        } catch (SQLException e) {
            throw failure("load the ban history", e);
        }
        return entries;
    }

    @Override
    public Optional<KnownPlayer> findPlayerByName(String name) throws StorageException {
        String lower = name.toLowerCase(Locale.ROOT);
        String[] queries = {
                "SELECT uuid, player_name FROM " + players + " WHERE LOWER(player_name) = ? ORDER BY updated_at DESC",
                "SELECT uuid, player_name FROM " + history + " WHERE LOWER(player_name) = ? ORDER BY banned_at DESC"};
        try (Connection connection = connection()) {
            for (String query : queries) {
                try (PreparedStatement statement = connection.prepareStatement(query + " LIMIT 1")) {
                    statement.setString(1, lower);
                    try (ResultSet rows = statement.executeQuery()) {
                        if (rows.next()) {
                            UUID uuid = uuid(rows.getString(1));
                            if (uuid != null) {
                                return Optional.of(new KnownPlayer(uuid, rows.getString(2)));
                            }
                        }
                    }
                }
            }
        } catch (SQLException e) {
            throw failure("look up " + name, e);
        }
        return Optional.empty();
    }

    @Override
    public List<PlayerStats> loadPlayers() throws StorageException {
        return loadPlayersUpdatedSince(Long.MIN_VALUE);
    }

    @Override
    public List<PlayerStats> loadPlayersUpdatedSince(long since) throws StorageException {
        List<PlayerStats> out = new ArrayList<>();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT * FROM " + players + " WHERE updated_at >= ?")) {
            statement.setLong(1, since);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    UUID uuid = uuid(rows.getString("uuid"));
                    if (uuid == null) {
                        continue;
                    }
                    int lives = rows.getInt("lives");
                    if (rows.wasNull()) {
                        lives = PlayerStats.UNSET;
                    }
                    out.add(new PlayerStats(uuid, rows.getString("player_name"), lives,
                            rows.getLong("lives_updated_at"), rows.getInt("ban_level"), rows.getLong("last_death_at"),
                            rows.getString("last_death_cause"), rows.getLong("life_started_at"),
                            rows.getLong("longest_survival_ms"), rows.getInt("deaths"), rows.getInt("bans"),
                            rows.getLong("first_join_at"), rows.getInt("plugin_spectator") != 0,
                            rows.getInt("return_pending") != 0, nullableBoolean(rows, "show_actionbar"),
                            nullableBoolean(rows, "show_bossbar")));
                }
            }
        } catch (SQLException e) {
            throw failure("load player data", e);
        }
        return out;
    }

    @Override
    public void savePlayer(PlayerStats stats, Set<PlayerStats.Field> changed) throws StorageException {
        for (int attempt = 1; ; attempt++) {
            try (Connection connection = connection()) {
                connection.setAutoCommit(false);
                try {
                    long now = clock(connection);
                    // Only the fields this change touched: the rest of the row may hold a newer
                    // change from another server that this server's cache has not read yet.
                    int updated = updatePlayer(connection, stats, changed, now);
                    if (updated == 0) {
                        insertPlayer(connection, stats, now);
                    }
                    connection.commit();
                    return;
                } catch (SQLException e) {
                    connection.rollback();
                    throw e;
                } finally {
                    connection.setAutoCommit(true);
                }
            } catch (SQLException e) {
                // Two servers saving the same new player at once: both find no row and both
                // insert. The loser fails on the primary key (or, on MySQL/MariaDB, on the gap
                // lock both UPDATEs took); run again, the row is there now and is updated.
                if (attempt < 3 && isConflict(e)) {
                    continue;
                }
                throw failure("save player data of " + stats.name(), e);
            }
        }
    }

    /** A duplicate key, a deadlock or a busy database: another writer got there first. */
    private static boolean isConflict(SQLException e) {
        String state = e.getSQLState();
        if (state != null && (state.startsWith("23") || state.startsWith("40"))) {
            return true;
        }
        // SQLite: SQLITE_BUSY (5) and SQLITE_CONSTRAINT (19); the driver sets no SQL state.
        return e.getErrorCode() == 5 || e.getErrorCode() == 19;
    }

    /** UPDATE of the changed fields; the number of rows found (0 when the player has no row). */
    private int updatePlayer(Connection connection, PlayerStats stats, Set<PlayerStats.Field> changed, long now)
            throws SQLException {
        List<String> columns = new ArrayList<>();
        List<SqlValue> values = new ArrayList<>();
        for (PlayerStats.Field field : changed) {
            switch (field) {
                case NAME -> {
                    columns.add("player_name");
                    values.add((p, i) -> p.setString(i, clip(stats.name(), 36)));
                }
                case LIVES -> {
                    columns.add("lives");
                    values.add((p, i) -> setLives(p, i, stats));
                    columns.add("lives_updated_at");
                    values.add((p, i) -> p.setLong(i, stats.livesUpdatedAt()));
                }
                case BAN_LEVEL -> {
                    columns.add("ban_level");
                    values.add((p, i) -> p.setInt(i, stats.banLevel()));
                }
                case LAST_DEATH -> {
                    columns.add("last_death_at");
                    values.add((p, i) -> p.setLong(i, stats.lastDeathAt()));
                    columns.add("last_death_cause");
                    values.add((p, i) -> p.setString(i, clip(stats.lastDeathCause(), 64)));
                }
                case LIFE_STARTED_AT -> {
                    columns.add("life_started_at");
                    values.add((p, i) -> p.setLong(i, stats.lifeStartedAt()));
                }
                case LONGEST_SURVIVAL -> {
                    columns.add("longest_survival_ms");
                    values.add((p, i) -> p.setLong(i, stats.longestSurvivalMs()));
                }
                case DEATHS -> {
                    columns.add("deaths");
                    values.add((p, i) -> p.setInt(i, stats.deaths()));
                }
                case BANS -> {
                    columns.add("bans");
                    values.add((p, i) -> p.setInt(i, stats.bans()));
                }
                case FIRST_JOIN -> {
                    columns.add("first_join_at");
                    values.add((p, i) -> p.setLong(i, stats.firstJoinAt()));
                }
                case PLUGIN_SPECTATOR -> {
                    columns.add("plugin_spectator");
                    values.add((p, i) -> p.setInt(i, stats.pluginSpectator() ? 1 : 0));
                }
                case RETURN_PENDING -> {
                    columns.add("return_pending");
                    values.add((p, i) -> p.setInt(i, stats.returnPending() ? 1 : 0));
                }
                case ACTION_BAR -> {
                    columns.add("show_actionbar");
                    values.add((p, i) -> setNullableBoolean(p, i, stats.actionBar()));
                }
                case BOSS_BAR -> {
                    columns.add("show_bossbar");
                    values.add((p, i) -> setNullableBoolean(p, i, stats.bossBar()));
                }
            }
        }
        StringBuilder sql = new StringBuilder("UPDATE ").append(players).append(" SET ");
        for (String column : columns) {
            sql.append(column).append(" = ?, ");
        }
        sql.append("updated_at = ? WHERE uuid = ?");
        try (PreparedStatement update = connection.prepareStatement(sql.toString())) {
            int index = 1;
            for (SqlValue value : values) {
                value.set(update, index++);
            }
            update.setLong(index++, now);
            update.setString(index, stats.uuid().toString());
            return update.executeUpdate();
        }
    }

    private void insertPlayer(Connection connection, PlayerStats stats, long now) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO " + players + " (uuid, player_name, lives, lives_updated_at, ban_level,"
                        + " last_death_at, last_death_cause, life_started_at, longest_survival_ms, deaths,"
                        + " bans, first_join_at, plugin_spectator, return_pending, show_actionbar,"
                        + " show_bossbar, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, stats.uuid().toString());
            insert.setString(2, clip(stats.name(), 36));
            setLives(insert, 3, stats);
            insert.setLong(4, stats.livesUpdatedAt());
            insert.setInt(5, stats.banLevel());
            insert.setLong(6, stats.lastDeathAt());
            insert.setString(7, clip(stats.lastDeathCause(), 64));
            insert.setLong(8, stats.lifeStartedAt());
            insert.setLong(9, stats.longestSurvivalMs());
            insert.setInt(10, stats.deaths());
            insert.setInt(11, stats.bans());
            insert.setLong(12, stats.firstJoinAt());
            insert.setInt(13, stats.pluginSpectator() ? 1 : 0);
            insert.setInt(14, stats.returnPending() ? 1 : 0);
            setNullableBoolean(insert, 15, stats.actionBar());
            setNullableBoolean(insert, 16, stats.bossBar());
            insert.setLong(17, now);
            // Two servers inserting the same new player at once: see savePlayer.
            insert.executeUpdate();
        }
    }

    /** One parameter of a statement built at run time. */
    private interface SqlValue {
        void set(PreparedStatement statement, int index) throws SQLException;
    }

    private static void setLives(PreparedStatement statement, int index, PlayerStats stats) throws SQLException {
        if (stats.lives() == PlayerStats.UNSET) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, stats.lives());
        }
    }

    @Override
    public void insertDeath(DeathRecord death) throws StorageException {
        try (Connection connection = connection()) {
            try (PreparedStatement exists = connection.prepareStatement(
                    "SELECT 1 FROM " + deaths + " WHERE uuid = ? AND died_at = ?")) {
                exists.setString(1, death.uuid().toString());
                exists.setLong(2, death.diedAt());
                try (ResultSet rows = exists.executeQuery()) {
                    if (rows.next()) {
                        return;
                    }
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + deaths + " (uuid, player_name, died_at, category, killer, killer_uuid,"
                            + " killer_rewarded, lives_left, banned, combat_log, survival_ms, cause, world, x, y, z)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                insert.setString(1, death.uuid().toString());
                insert.setString(2, clip(death.name(), 36));
                insert.setLong(3, death.diedAt());
                insert.setString(4, clip(death.category(), 16));
                insert.setString(5, clip(death.killer(), 64));
                insert.setString(6, death.killerUuid() == null ? null : death.killerUuid().toString());
                insert.setInt(7, death.killerRewarded() ? 1 : 0);
                insert.setInt(8, death.livesLeft());
                insert.setInt(9, death.banned() ? 1 : 0);
                insert.setInt(10, death.combatLog() ? 1 : 0);
                insert.setLong(11, death.survivalMs());
                setDeath(insert, 12, death.death());
                insert.executeUpdate();
            }
        } catch (SQLException e) {
            throw failure("record the death of " + death.name(), e);
        }
    }

    @Override
    public List<DeathRecord> deaths(UUID uuid, int limit) throws StorageException {
        List<DeathRecord> out = new ArrayList<>();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT * FROM " + deaths + " WHERE uuid = ? ORDER BY died_at DESC, id DESC LIMIT ?")) {
            statement.setString(1, uuid.toString());
            statement.setInt(2, Math.max(1, limit));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String cause = rows.getString("cause");
                    String world = rows.getString("world");
                    DeathInfo info = cause == null && world == null ? null
                            : new DeathInfo(cause, world, rows.getDouble("x"), rows.getDouble("y"), rows.getDouble("z"));
                    int livesLeft = rows.getInt("lives_left");
                    if (rows.wasNull()) {
                        livesLeft = -1;
                    }
                    out.add(new DeathRecord(uuid, rows.getString("player_name"), rows.getLong("died_at"), info,
                            rows.getString("category"), rows.getString("killer"), uuid(rows.getString("killer_uuid")),
                            rows.getInt("killer_rewarded") != 0, livesLeft, rows.getInt("banned") != 0,
                            rows.getInt("combat_log") != 0, rows.getLong("survival_ms")));
                }
            }
        } catch (SQLException e) {
            throw failure("load the deaths", e);
        }
        return out;
    }

    @Override
    public long lastKillerReward(UUID killer, UUID victim) throws StorageException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT MAX(died_at) FROM " + deaths
                             + " WHERE killer_uuid = ? AND uuid = ? AND killer_rewarded = 1")) {
            statement.setString(1, killer.toString());
            statement.setString(2, victim.toString());
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    long at = rows.getLong(1);
                    return rows.wasNull() ? 0L : at;
                }
                return 0L;
            }
        } catch (SQLException e) {
            throw failure("look up kill rewards", e);
        }
    }

    @Override
    public synchronized void close() {
        HikariDataSource source = dataSource;
        dataSource = null;
        if (source != null) {
            source.close();
        }
    }

    /** Binds cause, world, x, y, z at {@code index..index+4}. */
    private static void setDeath(PreparedStatement statement, int index, DeathInfo death) throws SQLException {
        if (death == null) {
            statement.setNull(index, Types.VARCHAR);
            statement.setNull(index + 1, Types.VARCHAR);
            statement.setNull(index + 2, Types.DOUBLE);
            statement.setNull(index + 3, Types.DOUBLE);
            statement.setNull(index + 4, Types.DOUBLE);
        } else {
            statement.setString(index, clip(death.cause(), 64));
            statement.setString(index + 1, clip(death.world(), 128));
            statement.setDouble(index + 2, death.x());
            statement.setDouble(index + 3, death.y());
            statement.setDouble(index + 4, death.z());
        }
    }

    private static Boolean nullableBoolean(ResultSet rows, String column) throws SQLException {
        int value = rows.getInt(column);
        return rows.wasNull() ? null : value != 0;
    }

    private static void setNullableBoolean(PreparedStatement statement, int index, Boolean value)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value ? 1 : 0);
        }
    }

    private static void setNullableLong(PreparedStatement statement, int index, Long value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.BIGINT);
        } else {
            statement.setLong(index, value);
        }
    }

    private static String clip(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private static UUID uuid(String text) {
        if (text == null) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static StorageException failure(String action, SQLException e) {
        return new StorageException("Could not " + action + ": " + DataSources.rootMessage(e), e);
    }
}
