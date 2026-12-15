package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;

/**
 * Which JDBC driver storage type mysql uses: the plugin names it from the server's libraries (the
 * relocated HikariCP would not find the server's driver through DriverManager), and a server
 * without one gets a message that says what to do instead of a pool error.
 */
class DriverSelectionTest {

    /** A loader that sees only the JDK, as a plugin would on a server that ships no driver. */
    private static final ClassLoader JDK_ONLY = new ClassLoader(null) {
    };

    @Test
    void theMysqlConnectorComesFirst() {
        assertEquals(DataSources.MYSQL_DRIVER, DataSources.mysqlDriver(name -> true));
    }

    @Test
    void theMariadbConnectorIsUsedWhenItIsTheOnlyOne() {
        assertEquals(DataSources.MARIADB_DRIVER,
                DataSources.mysqlDriver(Set.of(DataSources.MARIADB_DRIVER, DataSources.LEGACY_MYSQL_DRIVER)::contains));
    }

    @Test
    void theLegacyMysqlNameIsTheLastResort() {
        assertEquals(DataSources.LEGACY_MYSQL_DRIVER,
                DataSources.mysqlDriver(Set.of(DataSources.LEGACY_MYSQL_DRIVER)::contains));
    }

    @Test
    void noDriverIsNull() {
        assertNull(DataSources.mysqlDriver(name -> false));
    }

    @Test
    void aDriverIsFoundThroughAnyOfTheLoaders() {
        // The test classpath has mysql-connector-j, as a server's libraries do.
        ClassLoader withDriver = DriverSelectionTest.class.getClassLoader();
        assertFalse(DataSources.loadable(List.of(JDK_ONLY)).test(DataSources.MYSQL_DRIVER));
        assertTrue(DataSources.loadable(List.of(JDK_ONLY, withDriver)).test(DataSources.MYSQL_DRIVER));
        assertEquals(DataSources.MYSQL_DRIVER,
                DataSources.mysqlDriver(DataSources.loadable(List.of(JDK_ONLY, withDriver))));
    }

    @Test
    void withoutADriverThePoolIsNotBuiltAndTheMessageSaysWhatToDo(@TempDir Path folder) {
        StorageSettings settings = new StorageSettings(StorageType.MYSQL, "unused.db", "127.0.0.1", 1, "db",
                "user", "", false, true, Map.of(), StorageSettings.DEFAULT_TABLE_PREFIX, 2, 1_000, 30_000, 10_000);

        StorageException error = assertThrows(StorageException.class,
                () -> DataSources.create(settings, folder, "test", List.of(JDK_ONLY)));

        assertTrue(error.getMessage().startsWith("No MySQL/MariaDB JDBC driver found on this server"),
                error.getMessage());
        for (String driver : DataSources.MYSQL_DRIVERS) {
            assertTrue(error.getMessage().contains(driver), error.getMessage());
        }
        assertTrue(error.getMessage().contains("set storage.type to sqlite"), error.getMessage());
    }

    @Test
    void theMessageNamesEachDriverOnceAlsoWhenSpigotRewroteTheLegacyName() {
        // On Spigot, CraftBukkit's commodore rewrites the literal com.mysql.jdbc.Driver in plugin
        // classes to com.mysql.cj.jdbc.Driver, so the list the plugin sees names that one twice.
        String message = DataSources.noMysqlDriverMessage(
                List.of(DataSources.MYSQL_DRIVER, DataSources.MARIADB_DRIVER, DataSources.MYSQL_DRIVER));

        assertTrue(message.contains("(looked for com.mysql.cj.jdbc.Driver, org.mariadb.jdbc.Driver)"), message);
    }
}
