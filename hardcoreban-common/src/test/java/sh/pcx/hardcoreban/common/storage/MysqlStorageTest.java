package sh.pcx.hardcoreban.common.storage;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;

/**
 * The storage contract against a real MySQL or MariaDB server. Skipped unless
 * {@code HARDCOREBAN_TEST_MYSQL_URL} is set, e.g.
 * {@code mysql://user:password@127.0.0.1:3306/hardcoreban_test}. Every test uses its own table
 * prefix and drops its tables afterwards; the 1.1.x table name is fixed, so do not point this
 * at a database that holds a real {@code hardcoreban_bans} table.
 */
@EnabledIfEnvironmentVariable(named = "HARDCOREBAN_TEST_MYSQL_URL", matches = ".+")
class MysqlStorageTest extends StorageContractTest {

    @Override
    StorageSettings settings() {
        URI uri = URI.create(System.getenv("HARDCOREBAN_TEST_MYSQL_URL"));
        String user = "root";
        String password = "";
        if (uri.getRawUserInfo() != null) {
            String[] parts = uri.getRawUserInfo().split(":", 2);
            user = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            password = parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
        }
        String database = uri.getPath() == null || uri.getPath().length() <= 1 ? "hardcoreban_test"
                : uri.getPath().substring(1);
        String prefix = "t" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x10000, 0xfffff)) + "_";
        return new StorageSettings(StorageType.MYSQL, "bans.db", uri.getHost(), uri.getPort() < 0 ? 3306 : uri.getPort(),
                database, user, password, false, Map.of("allowPublicKeyRetrieval", "true"), prefix, 2, 5_000,
                30_000, 10_000);
    }

    @Override
    void cleanUp() throws Exception {
        dropAll();
    }
}
