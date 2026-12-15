package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;

/**
 * A driver handed in by the caller (the Velocity plugin's bundled MariaDB driver, loaded in a class
 * loader of its own): the pool connects through that instance, never through DriverManager or a
 * driver found by name, with the URL and properties of its kind.
 */
class GivenDriverTest {

    /** Records what it was asked to connect to and refuses. */
    static class RecordingDriver implements Driver {
        final List<String> urls = new ArrayList<>();
        final List<Properties> infos = new ArrayList<>();

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            urls.add(url);
            infos.add(info);
            throw new SQLException("refused by the recording driver");
        }

        @Override
        public boolean acceptsURL(String url) {
            return true;
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }
    }

    private static StorageSettings settings(boolean ssl, Map<String, String> properties) {
        return settings(ssl, true, properties);
    }

    private static StorageSettings settings(boolean ssl, boolean verify, Map<String, String> properties) {
        return new StorageSettings(StorageType.MYSQL, "unused.db", "db.example", 3307, "bans", "hcb", "secret",
                ssl, verify, properties, StorageSettings.DEFAULT_TABLE_PREFIX, 2, 1_000, 30_000, 10_000);
    }

    @Test
    void thePoolConnectsThroughTheGivenDriverWithItsLogin(@TempDir Path folder) {
        RecordingDriver driver = new RecordingDriver();

        StorageException error = assertThrows(StorageException.class,
                () -> DataSources.create(settings(false, Map.of()), folder, "test", driver));

        assertTrue(error.getMessage().contains("refused by the recording driver"), error.getMessage());
        assertTrue(!driver.urls.isEmpty(), "the given driver was never asked");
        // Not a MariaDB driver by name: the MySQL URL and modes.
        assertEquals("jdbc:mysql://db.example:3307/bans", driver.urls.get(0));
        Properties info = driver.infos.get(0);
        assertEquals("hcb", info.getProperty("user"));
        assertEquals("secret", info.getProperty("password"));
        assertEquals("DISABLED", info.getProperty("sslMode"));
        assertEquals("1000", info.getProperty("connectTimeout"));
    }

    @Test
    void mariadbGetsItsOwnUrlAndSslModes() {
        assertEquals("jdbc:mariadb://db.example:3307/bans",
                DataSources.mysqlUrl(DataSources.MARIADB_DRIVER, settings(false, Map.of())));
        assertEquals("disable", sslMode(DataSources.MARIADB_DRIVER, false, true));
        assertEquals("disable", sslMode(DataSources.MARIADB_DRIVER, false, false));
        // ssl-verify (the default): the certificate and the host name are checked.
        assertEquals("verify-full", sslMode(DataSources.MARIADB_DRIVER, true, true));
        // ssl-verify: false, what a config with ssl: true from before 2.1.2 is migrated to.
        assertEquals("trust", sslMode(DataSources.MARIADB_DRIVER, true, false));
    }

    @Test
    void mysqlConnectorJGetsItsOwnSslModes() {
        assertEquals("DISABLED", sslMode(DataSources.MYSQL_DRIVER, false, true));
        assertEquals("DISABLED", sslMode(DataSources.MYSQL_DRIVER, false, false));
        assertEquals("VERIFY_IDENTITY", sslMode(DataSources.MYSQL_DRIVER, true, true));
        assertEquals("REQUIRED", sslMode(DataSources.MYSQL_DRIVER, true, false));
    }

    @Test
    void connectorJ5GetsTheOldSslOptions() {
        Properties verified = DataSources.mysqlProperties(DataSources.LEGACY_MYSQL_DRIVER, settings(true, true, Map.of()));
        assertEquals("true", verified.getProperty("useSSL"));
        assertEquals("true", verified.getProperty("requireSSL"));
        assertEquals("true", verified.getProperty("verifyServerCertificate"));
        assertEquals(null, verified.getProperty("sslMode"));

        Properties unverified = DataSources.mysqlProperties(DataSources.LEGACY_MYSQL_DRIVER, settings(true, false, Map.of()));
        assertEquals("true", unverified.getProperty("useSSL"));
        assertEquals("false", unverified.getProperty("verifyServerCertificate"));

        Properties off = DataSources.mysqlProperties(DataSources.LEGACY_MYSQL_DRIVER, settings(false, true, Map.of()));
        assertEquals("false", off.getProperty("useSSL"));
        assertEquals("false", off.getProperty("requireSSL"));
        assertEquals("false", off.getProperty("verifyServerCertificate"));
    }

    @Test
    void aTrustStoreIsGivenThroughTheProperties() {
        Properties mariadb = DataSources.mysqlProperties(DataSources.MARIADB_DRIVER,
                settings(true, true, Map.of("serverSslCert", "/srv/db-ca.pem")));
        assertEquals("verify-full", mariadb.getProperty("sslMode"));
        assertEquals("/srv/db-ca.pem", mariadb.getProperty("serverSslCert"));

        Properties mysql = DataSources.mysqlProperties(DataSources.MYSQL_DRIVER, settings(true, true,
                Map.of("trustCertificateKeyStoreUrl", "file:/srv/db-ca.p12", "trustCertificateKeyStoreType", "PKCS12")));
        assertEquals("VERIFY_IDENTITY", mysql.getProperty("sslMode"));
        assertEquals("file:/srv/db-ca.p12", mysql.getProperty("trustCertificateKeyStoreUrl"));
    }

    private static String sslMode(String driver, boolean ssl, boolean verify) {
        return DataSources.mysqlProperties(driver, settings(ssl, verify, Map.of())).getProperty("sslMode");
    }

    @Test
    void theOwnersPropertiesWin() {
        Properties properties = DataSources.mysqlProperties(DataSources.MARIADB_DRIVER,
                settings(false, Map.of("sslMode", "verify-full", "allowPublicKeyRetrieval", "true")));

        assertEquals("verify-full", properties.getProperty("sslMode"));
        assertEquals("true", properties.getProperty("allowPublicKeyRetrieval"));
        assertEquals("UTF-8", properties.getProperty("characterEncoding"));
    }

    @Test
    void aDriverThatDoesNotTakeTheUrlIsAnErrorNotANullConnection() {
        Driver declining = new RecordingDriver() {
            @Override
            public Connection connect(String url, Properties info) {
                return null;
            }
        };
        DriverDataSource source = new DriverDataSource(declining, "jdbc:mysql://h:1/d", new Properties());

        SQLException error = assertThrows(SQLException.class, () -> source.getConnection("u", "p"));
        assertTrue(error.getMessage().contains("does not accept jdbc:mysql://h:1/d"), error.getMessage());
    }

    @Test
    void theDataSourceKeepsItsOwnCopyOfTheProperties() throws Exception {
        RecordingDriver driver = new RecordingDriver();
        Properties properties = new Properties();
        properties.setProperty("sslMode", "disable");
        DriverDataSource source = new DriverDataSource(driver, "jdbc:mariadb://h:1/d", properties);
        properties.setProperty("sslMode", "changed later");

        assertThrows(SQLException.class, () -> source.getConnection("u", "p"));
        assertThrows(SQLException.class, source::getConnection);

        assertEquals("disable", driver.infos.get(0).getProperty("sslMode"));
        assertEquals("u", driver.infos.get(0).getProperty("user"));
        // Without a login, nothing is added.
        assertNull(driver.infos.get(1).getProperty("user"));
        assertSame(source, source.unwrap(DriverDataSource.class));
    }
}
