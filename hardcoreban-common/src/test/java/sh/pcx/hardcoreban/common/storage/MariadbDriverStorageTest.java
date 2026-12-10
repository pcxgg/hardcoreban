package sh.pcx.hardcoreban.common.storage;

import java.sql.Driver;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.testkit.TestDatabases;

/**
 * The storage contract through MariaDB Connector/J handed in as a driver instance, the way the
 * Velocity plugin uses the driver it bundles, against the real server {@code HARDCOREBAN_TEST_MYSQL_URL}
 * names (MySQL or MariaDB: the MariaDB driver speaks to both). Skipped without it.
 */
@EnabledIfEnvironmentVariable(named = TestDatabases.MYSQL_URL, matches = ".+")
class MariadbDriverStorageTest extends StorageContractTest {

    @Override
    protected StorageSettings settings() {
        return TestDatabases.mysql();
    }

    @Override
    protected Driver driver() {
        return DRIVER;
    }

    private static final Driver DRIVER = mariadbDriver();

    private static Driver mariadbDriver() {
        try {
            return (Driver) Class.forName(DataSources.MARIADB_DRIVER).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("MariaDB Connector/J is not on the test classpath", e);
        }
    }
}
