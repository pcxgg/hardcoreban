package sh.pcx.hardcoreban.velocity;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.testkit.StorageContract;
import sh.pcx.hardcoreban.common.testkit.TestDatabases;

/**
 * The test kit's storage contract through the driver the proxy really uses: the bundled MariaDB
 * Connector/J jar, loaded by {@link JdbcDriverLoader} in a class loader of its own, against the
 * MySQL or MariaDB server {@code HARDCOREBAN_TEST_MYSQL_URL} names. Skipped without it.
 */
@EnabledIfEnvironmentVariable(named = TestDatabases.MYSQL_URL, matches = ".+")
class BundledDriverStorageTest extends StorageContract {

    private static Path folder;
    private static URLClassLoader pluginJar;
    private static JdbcDriverLoader.Loaded driver;

    @BeforeAll
    static void loadTheBundledDriver() throws IOException {
        folder = Files.createTempDirectory("hcb-driver");
        Path jarRoot = folder.resolve("plugin-jar");
        Path driverJar = JdbcDriverLoaderTest.realDriverJar();
        Files.createDirectories(jarRoot.resolve(JdbcDriverLoader.BUNDLED_PATH));
        Files.copy(driverJar, jarRoot.resolve(JdbcDriverLoader.BUNDLED_PATH).resolve(driverJar.getFileName()));
        pluginJar = new URLClassLoader(new URL[] {jarRoot.toUri().toURL()}, null);
        driver = JdbcDriverLoader.load(folder.resolve("data"), pluginJar, driverJar.getFileName().toString(),
                warning -> {
                    throw new AssertionError(warning);
                });
    }

    @AfterAll
    static void closeTheDriver() throws IOException {
        driver.close();
        pluginJar.close();
    }

    @Override
    protected StorageSettings settings() {
        return TestDatabases.mysql();
    }

    @Override
    protected Driver driver() {
        return driver.driver();
    }
}
