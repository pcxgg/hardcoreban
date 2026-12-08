package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.service.PluginLog;

/** The behaviour every {@link BanStorage} backend must show; subclasses supply the database. */
abstract class StorageContractTest {

    static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    static final UUID CAROL = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    static final UUID DAVE = UUID.fromString("00000000-0000-0000-0000-00000000000d");

    @TempDir
    Path dataFolder;

    StorageSettings settings;
    final List<String> infos = new ArrayList<>();
    private final List<SqlBanStorage> opened = new ArrayList<>();

    /** Settings for an empty database (unique table prefix for shared servers). */
    abstract StorageSettings settings();

    /** Drops what the test created. */
    abstract void cleanUp() throws Exception;

    @BeforeEach
    void setUp() {
        settings = settings();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (SqlBanStorage storage : opened) {
            storage.close();
        }
        cleanUp();
    }

    SqlBanStorage open(boolean readOnly) {
        SqlBanStorage storage = new SqlBanStorage(settings, dataFolder, readOnly, infos::add);
        opened.add(storage);
        return storage;
    }

    SqlBanStorage writer() throws StorageException {
        SqlBanStorage storage = open(false);
        storage.init();
        return storage;
    }

    void sql(String... statements) throws Exception {
        try (HikariDataSource source = DataSources.create(settings, dataFolder, "test");
             Connection connection = source.getConnection();
             Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    long count(String table, String where) throws Exception {
        try (HikariDataSource source = DataSources.create(settings, dataFolder, "test");
             Connection connection = source.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table
                     + (where == null ? "" : " WHERE " + where))) {
            rows.next();
            return rows.getLong(1);
        }
    }

    int schemaVersion() throws Exception {
        try (HikariDataSource source = DataSources.create(settings, dataFolder, "test");
             Connection connection = source.getConnection()) {
            return Migrations.currentVersion(connection, settings.tablePrefix());
        }
    }

    static Ban deathBan(UUID uuid, String name, long at, long until) {
        return new Ban(uuid, name, at, until, BanSource.DEATH, BanMode.BAN, 1, "Died", "death",
                new DeathInfo("LAVA", "world_nether", 1.5, 64, -3.25));
    }

    // ------------------------------------------------------------------ schema

    @Test
    void createsTheCurrentSchemaOnAnEmptyDatabase() throws Exception {
        writer();
        assertEquals(Migrations.CURRENT_VERSION, schemaVersion());
        assertEquals(0, count(settings.table("active_bans"), null));
        writer(); // re-init on a current schema is a no-op
        assertEquals(Migrations.CURRENT_VERSION, count(settings.table("schema_version"), null), "one row per step");
    }

    @Test
    void readOnlyClientsWaitForAWriterToCreateTheSchema() throws Exception {
        SqlBanStorage reader = open(true);
        assertThrows(SchemaNotReadyException.class, reader::init);
        writer().insertBan(deathBan(ALICE, "Alice", 1_000, 9_000));
        reader.init();
        assertEquals(1, reader.loadActiveBans().size());
    }

    @Test
    void refusesASchemaFromANewerVersion() throws Exception {
        writer();
        sql("INSERT INTO " + settings.table("schema_version") + " (version, applied_at) VALUES (99, 0)");
        StorageException error = assertThrows(StorageException.class, () -> open(false).init());
        assertTrue(error.getMessage().contains("newer"), error.getMessage());
        assertThrows(SchemaNotReadyException.class, () -> open(true).init());
    }

    /**
     * Two servers starting at once on an empty shared database both run the migration. The one
     * that records a version second must take it as done, not fail on the duplicate key ("Cannot
     * prepare the database: Duplicate entry '2' for key 'PRIMARY'").
     */
    @Test
    void twoServersPreparingAnEmptyDatabaseAtOnceBothStart() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 8; round++) {
                dropAll();
                SqlBanStorage one = open(false);
                SqlBanStorage two = open(false);
                CyclicBarrier start = new CyclicBarrier(2);
                Future<?> a = threads.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    one.init();
                    return null;
                });
                Future<?> b = threads.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    two.init();
                    return null;
                });
                try {
                    a.get(30, TimeUnit.SECONDS);
                    b.get(30, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    fail("round " + round + ": " + e.getCause(), e.getCause());
                }
                one.close();
                two.close();
                assertEquals(Migrations.CURRENT_VERSION, schemaVersion(), "round " + round);
            }
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void storageClockIsCloseToLocalTime() throws Exception {
        long clock = writer().currentTimeMillis();
        assertTrue(Math.abs(clock - System.currentTimeMillis()) < 60_000, "clock " + clock);
    }

    // ------------------------------------------------------------------ bans

    @Test
    void insertLoadAndLift() throws Exception {
        SqlBanStorage storage = writer();
        Ban ban = deathBan(ALICE, "Alice", 1_000, 90_000_000_000L);
        Ban permanent = Ban.simple(BOB, "Bob", 2_000, Ban.PERMANENT, BanSource.ADMIN, "grief", "Admin");
        storage.insertBan(ban);
        storage.insertBan(permanent);
        storage.insertBan(ban); // idempotent

        List<Ban> active = storage.loadActiveBans();
        assertEquals(2, active.size());
        Ban loaded = active.stream().filter(b -> b.uuid().equals(ALICE)).findFirst().orElseThrow();
        assertEquals(90_000_000_000L, loaded.expiresAt());
        assertEquals(1, loaded.banLevel());
        assertEquals(BanSource.DEATH, loaded.source());
        assertNull(loaded.death(), "the active table does not carry death details");
        assertTrue(active.stream().anyMatch(b -> b.uuid().equals(BOB) && b.isPermanent()));
        assertEquals(1, count(settings.table("ban_history"), "uuid = '" + ALICE + "'"));

        storage.liftBan(ban, LiftType.REVIVED, 5_000, "Bob", "teammate revived her");
        storage.liftBan(ban, LiftType.REVIVED, 6_000, "Bob", "again"); // idempotent
        assertEquals(1, storage.loadActiveBans().size());

        List<HistoryEntry> history = storage.history(ALICE, 10);
        assertEquals(1, history.size());
        HistoryEntry entry = history.get(0);
        assertFalse(entry.isOpen());
        assertEquals(5_000L, entry.liftedAt());
        assertEquals("Bob", entry.liftedBy());
        assertEquals("teammate revived her", entry.liftReason());
        assertEquals(LiftType.REVIVED, entry.liftType());
        assertEquals(new DeathInfo("LAVA", "world_nether", 1.5, 64, -3.25), entry.ban().death());
        assertEquals(89_999_999_000L, entry.ban().durationMillis());
    }

    @Test
    void aNewBanReplacesTheOldOneAndLiftingTheOldOneLeavesTheNewOne() throws Exception {
        SqlBanStorage storage = writer();
        Ban first = deathBan(ALICE, "Alice", 1_000, 10_000);
        Ban second = Ban.simple(ALICE, "Alice", 2_000, 20_000, BanSource.ADMIN, null, "Admin");
        storage.insertBan(first);
        storage.insertBan(second);
        storage.liftBan(first, LiftType.PARDONED, 3_000, "Admin", null);

        List<Ban> active = storage.loadActiveBans();
        assertEquals(1, active.size());
        assertEquals(2_000, active.get(0).createdAt());
        List<HistoryEntry> history = storage.history(ALICE, 10);
        assertEquals(2, history.size());
        assertTrue(history.get(0).isOpen());
        assertEquals(LiftType.REPLACED, history.get(1).liftType());
        assertEquals(2_000L, history.get(1).liftedAt());
    }

    @Test
    void updateExpiryTouchesOnlyThatBan() throws Exception {
        SqlBanStorage storage = writer();
        Ban ban = deathBan(ALICE, "Alice", 1_000, 10_000);
        storage.insertBan(ban);
        storage.updateExpiry(ban, 50_000);
        assertEquals(50_000, storage.loadActiveBans().get(0).expiresAt());
        assertEquals(49_000, storage.history(ALICE, 1).get(0).ban().durationMillis());
        storage.updateExpiry(ban, Ban.PERMANENT);
        assertTrue(storage.loadActiveBans().get(0).isPermanent());
        storage.updateExpiry(deathBan(ALICE, "Alice", 999, 1), 2); // other createdAt: no-op
        assertTrue(storage.loadActiveBans().get(0).isPermanent());
    }

    @Test
    void findsPlayersByNameCaseInsensitively() throws Exception {
        SqlBanStorage storage = writer();
        storage.insertBan(deathBan(ALICE, "Alice", 1_000, 10_000));
        storage.savePlayer(PlayerStats.empty(BOB, "Bob_The_Builder"));
        assertEquals(new KnownPlayer(ALICE, "Alice"), storage.findPlayerByName("ALICE").orElseThrow());
        assertEquals(new KnownPlayer(BOB, "Bob_The_Builder"),
                storage.findPlayerByName("bob_the_builder").orElseThrow());
        assertTrue(storage.findPlayerByName("nobody").isEmpty());
    }

    // ------------------------------------------------------------------ players and deaths

    @Test
    void playerRowsRoundTrip() throws Exception {
        SqlBanStorage storage = writer();
        PlayerStats untouched = PlayerStats.empty(ALICE, "Alice");
        PlayerStats full = new PlayerStats(BOB, "Bob", 2, 5_000, 3, 6_000, "VOID", 7_000, 8_000, 4, 3, 1_000,
                true, true, Boolean.FALSE, Boolean.TRUE);
        storage.savePlayer(untouched);
        storage.savePlayer(full);
        storage.savePlayer(full.withLives(1, 9_000)); // replaces

        List<PlayerStats> rows = storage.loadPlayers();
        assertEquals(2, rows.size());
        assertEquals(untouched, rows.stream().filter(p -> p.uuid().equals(ALICE)).findFirst().orElseThrow());
        assertEquals(full.withLives(1, 9_000),
                rows.stream().filter(p -> p.uuid().equals(BOB)).findFirst().orElseThrow());
    }

    @Test
    void aSaveWritesOnlyTheChangedFields() throws Exception {
        SqlBanStorage first = writer();
        SqlBanStorage second = open(false);
        second.init();
        PlayerStats row = new PlayerStats(BOB, "Bob", 2, 5_000, 1, 6_000, "VOID", 7_000, 8_000, 4, 3, 1_000,
                true, false, null, null);
        first.savePlayer(row);

        // Both servers start from the same copy; each changes a different field.
        first.savePlayer(row.withLives(1, 9_000), EnumSet.of(PlayerStats.Field.LIVES));
        second.savePlayer(row.withBossBar(Boolean.FALSE).withPluginSpectator(false),
                EnumSet.of(PlayerStats.Field.BOSS_BAR, PlayerStats.Field.PLUGIN_SPECTATOR));

        assertEquals(List.of(row.withLives(1, 9_000).withBossBar(Boolean.FALSE).withPluginSpectator(false)),
                first.loadPlayers());
    }

    @Test
    void aPartialSaveOfAPlayerWithoutARowWritesTheWholeRow() throws Exception {
        SqlBanStorage storage = writer();
        PlayerStats stats = PlayerStats.empty(ALICE, "Alice").withFirstJoin(1_000).withLives(2, 1_000);
        storage.savePlayer(stats, EnumSet.of(PlayerStats.Field.LIVES));
        assertEquals(List.of(stats), storage.loadPlayers());
        // Unset lives and empty display choices are written as NULL and read back the same.
        storage.savePlayer(stats.withLives(PlayerStats.UNSET, 2_000).withActionBar(Boolean.TRUE).withActionBar(null),
                EnumSet.of(PlayerStats.Field.LIVES, PlayerStats.Field.ACTION_BAR));
        assertEquals(List.of(stats.withLives(PlayerStats.UNSET, 2_000)), storage.loadPlayers());
    }

    @Test
    void twoServersChangingOnePlayerThroughTheirCachesKeepBothChanges() throws Exception {
        writer().savePlayer(PlayerStats.empty(ALICE, "Alice").withFirstJoin(1_000));
        // Long refresh interval: neither server reads the other's change before writing its own.
        BanService.Options options = new BanService.Options(false, 600_000, 10_000, 0);
        BanService first = new BanService(open(false), Runnable::run, System::currentTimeMillis, QUIET, options,
                true, null);
        BanService second = new BanService(open(false), Runnable::run, System::currentTimeMillis, QUIET, options,
                true, null);
        try {
            first.start();
            second.start();
            assertTrue(first.isKnown() && second.isKnown());

            first.updateStats(ALICE, "Alice", stats -> stats.withLives(1, 5_000));
            second.updateStats(ALICE, "Alice", stats -> stats.withBossBar(Boolean.FALSE));
            assertEquals(0, first.status().pendingWrites());
            assertEquals(0, second.status().pendingWrites());

            assertEquals(List.of(PlayerStats.empty(ALICE, "Alice").withFirstJoin(1_000).withLives(1, 5_000)
                    .withBossBar(Boolean.FALSE)), writer().loadPlayers());
        } finally {
            first.close();
            second.close();
        }
    }

    private static final PluginLog QUIET = new PluginLog() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
        }

        @Override
        public void error(String message, Throwable error) {
            throw new AssertionError(message, error);
        }

        @Override
        public void debug(String message) {
        }
    };

    @Test
    void playerRowsCanBeReadByChangeTime() throws Exception {
        SqlBanStorage storage = writer();
        storage.savePlayer(PlayerStats.empty(ALICE, "Alice"));
        long between = storage.currentTimeMillis() + 1;
        Thread.sleep(5);
        storage.savePlayer(PlayerStats.empty(BOB, "Bob"));

        List<PlayerStats> changed = storage.loadPlayersUpdatedSince(between);
        assertEquals(List.of(BOB), changed.stream().map(PlayerStats::uuid).toList());
        assertEquals(2, storage.loadPlayersUpdatedSince(0).size());
    }

    @Test
    void deathsAndKillerRewards() throws Exception {
        SqlBanStorage storage = writer();
        DeathInfo where = new DeathInfo("PLAYER_ATTACK", "world", 0, 70, 0);
        storage.insertDeath(new DeathRecord(ALICE, "Alice", 1_000, where, "PLAYER", "Bob", BOB, true, 2, false,
                false, 60_000));
        storage.insertDeath(new DeathRecord(ALICE, "Alice", 1_000, where, "PLAYER", "Bob", BOB, true, 2, false,
                false, 60_000)); // idempotent
        storage.insertDeath(new DeathRecord(ALICE, "Alice", 5_000, where, "PLAYER", "Bob", BOB, false, 1, false,
                false, 4_000));
        storage.insertDeath(new DeathRecord(ALICE, "Alice", 9_000, null, "OTHER", null, null, false, -1, true,
                true, 0));

        List<DeathRecord> deaths = storage.deaths(ALICE, 10);
        assertEquals(3, deaths.size());
        assertEquals(9_000, deaths.get(0).diedAt());
        assertTrue(deaths.get(0).combatLog());
        assertTrue(deaths.get(0).banned());
        assertNull(deaths.get(0).death());
        assertNull(deaths.get(0).killerUuid());
        assertEquals(BOB, deaths.get(2).killerUuid());
        assertEquals(where, deaths.get(2).death());
        assertEquals(1_000, storage.lastKillerReward(BOB, ALICE));
        assertEquals(0, storage.lastKillerReward(ALICE, BOB));
    }

    // ------------------------------------------------------------------ 1.1.x migration

    /** The table exactly as 1.1.1 created it. */
    void createLegacyTable(long now) throws Exception {
        sql("CREATE TABLE " + Migrations.LEGACY_TABLE + " (uuid VARCHAR(36) PRIMARY KEY, player_name VARCHAR(36), "
                        + "expiry BIGINT, banned_by VARCHAR(36), banned_at BIGINT, reason VARCHAR(255))",
                legacyRow(ALICE, "Alice", now + 3_600_000, "Console", now - 1_000, "Death in hardcore mode"),
                legacyRow(BOB, "Bob", now - 60_000, "Console", now - 120_000, "Death in hardcore mode"),
                // 1.1.x overflow: a 30-day ban stored with an expiry before it was issued.
                legacyRow(CAROL, "Carol", now - 1_500_000_000L, "Console", now - 5_000, "Death in hardcore mode"),
                "INSERT INTO " + Migrations.LEGACY_TABLE + " (uuid, player_name, expiry) VALUES ('" + DAVE
                        + "', NULL, NULL)");
    }

    static String legacyRow(UUID uuid, String name, long expiry, String by, long at, String reason) {
        return "INSERT INTO " + Migrations.LEGACY_TABLE + " VALUES ('" + uuid + "', '" + name + "', " + expiry
                + ", '" + by + "', " + at + ", '" + reason + "')";
    }

    @Test
    void migratesThe11xTable() throws Exception {
        long now = System.currentTimeMillis();
        createLegacyTable(now);
        assertEquals(1, schemaVersion());

        SqlBanStorage storage = writer();

        assertEquals(Migrations.CURRENT_VERSION, schemaVersion());
        assertTrue(infos.stream().anyMatch(i -> i.contains("imported 4 ban(s) from 1.1.x, 2 still active")),
                infos.toString());
        List<Ban> active = storage.loadActiveBans();
        assertEquals(2, active.size());
        Ban alice = active.stream().filter(b -> b.uuid().equals(ALICE)).findFirst().orElseThrow();
        assertEquals(BanSource.LEGACY, alice.source());
        assertEquals(now + 3_600_000, alice.expiresAt());
        assertEquals("Console", alice.bannedBy());
        Ban dave = active.stream().filter(b -> b.uuid().equals(DAVE)).findFirst().orElseThrow();
        assertTrue(dave.isPermanent());
        assertEquals(DAVE.toString(), dave.name());

        assertEquals(LiftType.EXPIRED, storage.history(BOB, 5).get(0).liftType());
        assertEquals(LiftType.EXPIRED, storage.history(CAROL, 5).get(0).liftType());
        assertTrue(storage.history(ALICE, 5).get(0).isOpen());
        assertEquals(4, storage.loadPlayers().size());
        assertTrue(storage.loadPlayers().stream().allMatch(p -> p.bans() == 1));
        assertTrue(storage.loadPlayers().stream().allMatch(PlayerStats::pluginSpectator),
                "1.1.x put banned players into spectator; 2.0 must restore them");

        assertFalse(Migrations.tableExists(rawConnection(), Migrations.LEGACY_TABLE));
        assertEquals(4, count(Migrations.LEGACY_BACKUP_TABLE, null));
    }

    @Test
    void migrationThatDiedHalfWayIsRerunWithoutDuplicates() throws Exception {
        long now = System.currentTimeMillis();
        createLegacyTable(now);
        writer().close();
        // Simulate a crash after the import but before the rename and the version stamp.
        sql("DELETE FROM " + settings.table("schema_version"),
                "ALTER TABLE " + Migrations.LEGACY_BACKUP_TABLE + " RENAME TO " + Migrations.LEGACY_TABLE);
        assertEquals(1, schemaVersion());

        SqlBanStorage storage = writer();

        assertEquals(Migrations.CURRENT_VERSION, schemaVersion());
        assertEquals(4, count(settings.table("ban_history"), null));
        assertEquals(2, storage.loadActiveBans().size());
        assertEquals(4, storage.loadPlayers().size());
        assertEquals(4, count(Migrations.LEGACY_BACKUP_TABLE, null));
    }

    private Connection connection;
    private HikariDataSource rawSource;

    Connection rawConnection() throws Exception {
        if (connection == null) {
            rawSource = DataSources.create(settings, dataFolder, "raw");
            connection = rawSource.getConnection();
        }
        return connection;
    }

    @AfterEach
    void closeRaw() throws SQLException {
        if (connection != null) {
            connection.close();
            rawSource.close();
        }
    }

    /** Drops every table the tests may have created under the current prefix. */
    void dropAll() throws Exception {
        List<String> tables = new ArrayList<>(List.of(Migrations.LEGACY_TABLE, Migrations.LEGACY_BACKUP_TABLE));
        for (String name : new String[] {"schema_version", "active_bans", "ban_history", "players", "deaths"}) {
            tables.add(settings.table(name));
        }
        try (HikariDataSource source = DataSources.create(settings, dataFolder, "cleanup");
             Connection c = source.getConnection();
             Statement statement = c.createStatement()) {
            for (String table : tables) {
                statement.execute("DROP TABLE IF EXISTS " + table);
            }
        }
    }
}
