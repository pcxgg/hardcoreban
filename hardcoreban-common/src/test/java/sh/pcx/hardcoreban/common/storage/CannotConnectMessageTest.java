package sh.pcx.hardcoreban.common.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.cert.CertPathValidatorException;
import java.sql.SQLNonTransientConnectionException;
import java.util.Map;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;

/** What the console says when the database cannot be reached, a certificate refusal above all. */
class CannotConnectMessageTest {

    private static StorageSettings mysql(boolean ssl, boolean verify) {
        return new StorageSettings(StorageType.MYSQL, "unused.db", "db.example", 3306, "bans", "hcb", "secret",
                ssl, verify, Map.of(), "hardcoreban_", 1, 3_000, 30_000, 10_000);
    }

    /** As the drivers nest it: a pool error around the SQL error around the TLS handshake. */
    private static RuntimeException refusedCertificate() {
        SSLHandshakeException handshake = new SSLHandshakeException("PKIX path validation failed");
        handshake.initCause(new CertPathValidatorException("Path does not chain with any of the trust anchors"));
        return new RuntimeException("Failed to initialize pool",
                new SQLNonTransientConnectionException("Could not connect to db.example:3306", handshake));
    }

    @Test
    void aCertificateThatDoesNotVerifyIsSaidInPlainWordsThenTheDriversText() {
        String message = DataSources.cannotConnect(mysql(true, true), refusedCertificate());

        assertTrue(message.startsWith("Cannot connect to MySQL/MariaDB (hcb@db.example:3306/bans, TLS verified): "
                + "the database server's certificate could not be verified, so the connection was refused."), message);
        assertTrue(message.contains("storage.mysql.ssl-verify"), message);
        assertTrue(message.contains("trustCertificateKeyStoreUrl"), message);
        assertTrue(message.contains("serverSslCert"), message);
        assertTrue(message.contains("(db.example)"), message);
        assertTrue(message.contains("https://docs.pcx.sh/hardcoreban/"), message);
        assertTrue(message.endsWith("The driver said: Path does not chain with any of the trust anchors."), message);
        assertTrue(!message.contains("secret"), "never the password");
    }

    @Test
    void otherFailuresAreTheDriversTextAlone() {
        RuntimeException refused = new RuntimeException("Failed to initialize pool",
                new SQLNonTransientConnectionException("Access denied for user 'hcb'"));

        assertEquals("Cannot connect to MySQL/MariaDB (hcb@db.example:3306/bans, TLS verified): Access denied for user 'hcb'",
                DataSources.cannotConnect(mysql(true, true), refused));
    }

    @Test
    void withoutVerificationACertificateIsNeverBlamed() {
        String message = DataSources.cannotConnect(mysql(true, false), refusedCertificate());

        assertEquals("Cannot connect to MySQL/MariaDB (hcb@db.example:3306/bans, TLS NOT verified): "
                + "Path does not chain with any of the trust anchors", message);
    }

    @Test
    void aSentenceGetsOneFullStop() {
        assertEquals("database is down.", DataSources.sentence("database is down"));
        assertEquals("Already one.", DataSources.sentence("Already one."));
        assertEquals("Really?", DataSources.sentence("Really?"));
    }
}
