package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.testkit.TestDatabases;

/**
 * {@code ssl-verify} against a real server whose certificate is for the name {@code localhost}
 * only and issued by a throwaway authority, through MariaDB Connector/J (the Velocity jar's driver)
 * and MySQL Connector/J (the one Spigot and Paper ship). With the authority given in the storage
 * properties the connection is made and encrypted; without it, or under a name the certificate is
 * not for ({@code 127.0.0.1}), it is refused; {@code ssl-verify: false} connects encrypted without
 * checking.
 *
 * <p>Runs when {@value #CA} names the authority's PEM file and {@code HARDCOREBAN_TEST_MYSQL_URL}
 * the server (with {@code 127.0.0.1} as its host); skipped otherwise.
 */
@EnabledIfEnvironmentVariable(named = TestDatabases.MYSQL_URL, matches = ".+")
@EnabledIfEnvironmentVariable(named = SslVerifyServerTest.CA, matches = ".+")
class SslVerifyServerTest {

    static final String CA = "HARDCOREBAN_TEST_MYSQL_SSL_CA";

    @TempDir
    Path folder;

    private static StorageSettings with(String host, boolean ssl, boolean verify, Map<String, String> extra) {
        StorageSettings b = TestDatabases.mysql();
        Map<String, String> properties = new HashMap<>(b.properties());
        properties.putAll(extra);
        return new StorageSettings(b.type(), b.sqliteFile(), host, b.port(), b.database(), b.username(), b.password(),
                ssl, verify, properties, b.tablePrefix(), 1, 3_000, b.refreshIntervalMs(), b.retryIntervalMs());
    }

    /** The authority, as the named driver takes it through storage.mysql.properties. */
    private Map<String, String> trust(String driver) throws IOException, GeneralSecurityException {
        String ca = System.getenv(CA);
        if (driver.equals("mariadb")) {
            return Map.of("serverSslCert", ca);
        }
        Path store = folder.resolve("db-trust.p12");
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        try (InputStream in = new FileInputStream(ca)) {
            keyStore.setCertificateEntry("db-ca", CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        try (OutputStream out = Files.newOutputStream(store)) {
            keyStore.store(out, "changeit".toCharArray());
        }
        return Map.of("trustCertificateKeyStoreUrl", store.toUri().toString(), "trustCertificateKeyStoreType", "PKCS12",
                "trustCertificateKeyStorePassword", "changeit");
    }

    private HikariDataSource open(String driver, StorageSettings settings) throws Exception {
        if (driver.equals("mariadb")) {
            Driver instance = (Driver) Class.forName(DataSources.MARIADB_DRIVER).getDeclaredConstructor().newInstance();
            return DataSources.create(settings, folder, "ssl-test", instance);
        }
        // Connector/J is the first of MYSQL_DRIVERS on the test classpath, as on a Paper server.
        return DataSources.create(settings, folder, "ssl-test");
    }

    private static String cipher(Connection connection) throws Exception {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
            return rows.next() ? String.valueOf(rows.getString(2)) : "";
        }
    }

    private static void assertEncrypted(HikariDataSource source) throws Exception {
        try (Connection connection = source.getConnection()) {
            String cipher = cipher(connection);
            assertFalse(cipher.isBlank() || cipher.equals("null"), "encrypted: " + cipher);
        }
    }

    private static void assertRefusedByTheCheck(StorageException refused) {
        String message = refused.getMessage();
        assertTrue(message.startsWith("Cannot connect to"), message);
        assertTrue(message.contains("certificate could not be verified"), message);
        String driverText = message.substring(message.indexOf("The driver said: ") + "The driver said: ".length());
        assertTrue(Pattern.compile("(?i)certificat|hostname|trust anchor|identity|PKIX").matcher(driverText).find(),
                message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "mysql"})
    void theTrustedAuthorityAndTheRightNameConnectEncrypted(String driver) throws Exception {
        try (HikariDataSource source = open(driver, with("localhost", true, true, trust(driver)))) {
            assertEncrypted(source);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "mysql"})
    void withoutTheAuthorityTheSelfSignedServerIsRefused(String driver) {
        assertRefusedByTheCheck(assertThrows(StorageException.class,
                () -> open(driver, with("localhost", true, true, Map.of())).close()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "mysql"})
    void aNameTheCertificateIsNotForIsRefusedEvenWithTheAuthority(String driver) {
        assertRefusedByTheCheck(assertThrows(StorageException.class,
                () -> open(driver, with("127.0.0.1", true, true, trust(driver))).close()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "mysql"})
    void sslVerifyOffEncryptsWithoutChecking(String driver) throws Exception {
        try (HikariDataSource source = open(driver, with("127.0.0.1", true, false, Map.of()))) {
            assertEncrypted(source);
        }
    }
}
