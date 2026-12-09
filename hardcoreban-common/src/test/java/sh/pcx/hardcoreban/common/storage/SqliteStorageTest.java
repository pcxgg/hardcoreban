package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.sql.Connection;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.testkit.TestDatabases;

/** The storage contract against a SQLite file in a temporary folder. */
class SqliteStorageTest extends StorageContractTest {

    @Override
    protected StorageSettings settings() {
        return TestDatabases.sqlite();
    }

    @Test
    void theDatabaseFileAndItsFolderAreCreated() throws Exception {
        writer();
        assertTrue(Files.isRegularFile(dataFolder.resolve("data/test.db")));
    }

    /**
     * Two servers upgrading one 1.1.x file at once: the second read the version (1) before the
     * first took the write lock, then waited for it. It must find the step done under the lock
     * and report nothing, not "migrated from version 1 to 2: imported 4 ban(s)" a second time
     * (the race twoServersUpgradingA11xDatabaseAtOnceImportItOnce hits now and then, made certain
     * here: the first server migrates just before the second begins its step).
     */
    @Test
    void aServerThatReadTheVersionBeforeAnotherMigratedReportsNoImport() throws Exception {
        createLegacyTable(System.currentTimeMillis());
        try (HikariDataSource source = DataSources.create(settings, dataFolder, "test-second");
             Connection real = source.getConnection()) {
            AtomicBoolean firstServerRan = new AtomicBoolean();
            Connection second = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                        if (method.getName().equals("setAutoCommit") && Boolean.FALSE.equals(args[0])
                                && firstServerRan.compareAndSet(false, true)) {
                            // The first server starts, migrates and imports, all before this one's
                            // BEGIN IMMEDIATE.
                            writer().close();
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });

            Migrations.Result result = Migrations.migrate(second, SqlDialect.SQLITE, settings.tablePrefix(),
                    System.currentTimeMillis());

            assertTrue(firstServerRan.get());
            assertFalse(result.changed(), result.toString());
            assertEquals(0, result.importedHistory(), result.toString());
        }
        assertEquals(Migrations.CURRENT_VERSION, schemaVersion());
        assertEquals(4, count(settings.table("ban_history"), null));
        assertEquals(1, infos.stream().filter(line -> line.contains("imported 4 ban(s) from 1.1.x")).count(),
                infos.toString());
    }
}
