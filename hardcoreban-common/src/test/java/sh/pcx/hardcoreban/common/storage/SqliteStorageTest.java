package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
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
}
