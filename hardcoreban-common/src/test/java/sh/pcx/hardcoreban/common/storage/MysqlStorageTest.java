package sh.pcx.hardcoreban.common.storage;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.testkit.TestDatabases;

/**
 * The storage contract against a real MySQL or MariaDB server. Skipped unless
 * {@code HARDCOREBAN_TEST_MYSQL_URL} is set, e.g.
 * {@code mysql://user:password@127.0.0.1:3306/hardcoreban_test}. Every test uses its own table
 * prefix and drops its tables afterwards; the 1.1.x table name is fixed, so do not point this
 * at a database that holds a real {@code hardcoreban_bans} table.
 */
@EnabledIfEnvironmentVariable(named = TestDatabases.MYSQL_URL, matches = ".+")
class MysqlStorageTest extends StorageContractTest {

    @Override
    protected StorageSettings settings() {
        return TestDatabases.mysql();
    }
}
