package sh.pcx.hardcoreban.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigUpgradeTest {

    private static final String TEMPLATE = """
            # HardcoreBan 2.0
            config-version: 2

            # How long a death ban lasts.
            ban-duration: "24h"

            worlds:
              # Worlds that count as hardcore.
              hardcore-worlds:
                - world
              include-dimensions: true
              affect-all-worlds: false

            storage:
              type: sqlite
              mysql:
                host: localhost
                port: 3306
                password: ""
              pool:
                maximum-size: 2
            debug: false
            """;

    @Test
    void fillsValuesAndKeepsComments() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("ban-duration", "30d");
        values.put("worlds.hardcore-worlds", List.of("hc", "hc2"));
        values.put("storage.type", "mysql");
        values.put("storage.mysql.port", 3307);
        values.put("storage.mysql.password", "p\"w\\d");
        values.put("debug", true);
        values.put("check-interval", 60);
        List<String> unplaced = new ArrayList<>();

        String out = ConfigUpgrade.fill(TEMPLATE, values, unplaced);

        assertEquals(List.of("check-interval"), unplaced);
        assertTrue(out.contains("# How long a death ban lasts.\nban-duration: \"30d\"\n"), out);
        assertTrue(out.contains("  # Worlds that count as hardcore.\n  hardcore-worlds: [\"hc\", \"hc2\"]\n"
                + "  include-dimensions: true\n"), out);
        assertTrue(out.contains("storage:\n  type: \"mysql\"\n  mysql:\n    host: localhost\n    port: 3307\n"), out);
        assertTrue(out.contains("    password: \"p\\\"w\\\\d\"\n"), out);
        assertTrue(out.contains("  pool:\n    maximum-size: 2\ndebug: true\n"), out);
        assertTrue(out.startsWith("# HardcoreBan 2.0\nconfig-version: 2\n"));
    }

    @Test
    void sameNamedKeysInOtherSectionsAreNotTouched() {
        String template = "a:\n  port: 1\nb:\n  port: 2\n";
        List<String> unplaced = new ArrayList<>();
        assertEquals("a:\n  port: 1\nb:\n  port: 9\n", ConfigUpgrade.fill(template, Map.of("b.port", 9), unplaced));
        assertEquals(List.of(), unplaced);
    }

    @Test
    void backupNeverOverwritesAndUpgradeReplacesFile(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("config.yml");
        Files.writeString(config, "hardcore-world: hc\n");
        Files.writeString(dir.resolve("config.1.1.x-backup.yml"), "older backup\n");

        ConfigUpgrade.Result result = ConfigUpgrade.upgrade(config, TEMPLATE,
                Map.of("worlds.hardcore-worlds", List.of("hc")), "1.1.x");

        assertEquals(dir.resolve("config.1.1.x-backup-1.yml"), result.backup());
        assertEquals("hardcore-world: hc\n", Files.readString(result.backup()));
        assertEquals("older backup\n", Files.readString(dir.resolve("config.1.1.x-backup.yml")));
        assertTrue(Files.readString(config).contains("hardcore-worlds: [\"hc\"]"));
        assertTrue(Files.readString(config).contains("config-version: 2"));
        assertEquals(List.of(), result.unplaced());
        assertTrue(Files.notExists(dir.resolve("config.yml.tmp")));
    }

    private static final String WITH_SERVICE = """
            # Header
            config-version: 3

            # Log more.
            debug: false

            # The PCX service.
            # More: https://docs.pcx.sh/hardcoreban/
            service:
              # Off: never asked.
              enabled: true
              updates: true

            storage:
              type: "sqlite"
            """;

    @Test
    void aSectionIsAddedWithItsCommentBeforeTheKeyThatFollowsIt() {
        String old = """
                # Header
                config-version: 2
                debug: true # mine

                # My storage notes
                storage:
                  type: "mysql"
                """;

        String upgraded = ConfigUpgrade.setVersion(ConfigUpgrade.addSection(old, WITH_SERVICE, "service"), 3);

        assertEquals("""
                # Header
                config-version: 3
                debug: true # mine

                # The PCX service.
                # More: https://docs.pcx.sh/hardcoreban/
                service:
                  # Off: never asked.
                  enabled: true
                  updates: true

                # My storage notes
                storage:
                  type: "mysql"
                """, upgraded);
    }

    @Test
    void aSectionGoesAtTheEndWhenTheFollowingKeyIsMissingAndIsNeverAddedTwice() {
        String old = "config-version: 2\ndebug: false\n\n\n";
        String upgraded = ConfigUpgrade.addSection(old, WITH_SERVICE, "service");
        assertEquals("config-version: 2\ndebug: false\n\n# The PCX service.\n"
                + "# More: https://docs.pcx.sh/hardcoreban/\nservice:\n  # Off: never asked.\n  enabled: true\n"
                + "  updates: true\n", upgraded);

        assertEquals(upgraded, ConfigUpgrade.addSection(upgraded, WITH_SERVICE, "service"));
        String own = "service:\n  enabled: false\nstorage:\n  type: sqlite\n";
        assertEquals(own, ConfigUpgrade.addSection(own, WITH_SERVICE, "service"), "the admin's own section stays");
        assertEquals(old, ConfigUpgrade.addSection(old, WITH_SERVICE, "nothing-like-this"));
    }

    @Test
    void theVersionIsSetOrAdded() {
        assertEquals("a: 1\nconfig-version: 3\n", ConfigUpgrade.setVersion("a: 1\nconfig-version: 2\n", 3));
        assertEquals("config-version: 3\na: 1\n", ConfigUpgrade.setVersion("a: 1\n", 3));
    }

    private static final String SSL_TEMPLATE = """
            storage:
              mysql:
                host: "localhost"
                # Require an encrypted connection.
                ssl: false
                # Check the certificate.
                # false: only on a network you trust.
                ssl-verify: true
                properties: {}
            """;

    @Test
    void sslOnGetsSslVerifyFalseWithTheCommentAndAWarning() {
        String old = "storage:\n  mysql:\n    host: \"db.example\"\n    ssl: true # mine\n    properties: {}\n";

        ConfigUpgrade.SslVerifyUpgrade result = ConfigUpgrade.addSslVerify(old, SSL_TEMPLATE, true, "this server");

        assertEquals("storage:\n  mysql:\n    host: \"db.example\"\n    ssl: true # mine\n"
                + "    # Check the certificate.\n    # false: only on a network you trust.\n    ssl-verify: false\n"
                + "    properties: {}\n", result.text());
        assertTrue(result.warning().contains("NOT checked"), result.warning());
        assertTrue(result.warning().contains("between this server and the database"), result.warning());
        assertTrue(result.warning().contains("ssl-verify: true"), result.warning());
    }

    @Test
    void sslOffGetsTheDefaultAndNoWarning() {
        String old = "storage:\n    mysql:\n        ssl: false\n        properties: {}\n";

        ConfigUpgrade.SslVerifyUpgrade result = ConfigUpgrade.addSslVerify(old, SSL_TEMPLATE, false, "this server");

        // Indented like the file's own ssl line, not like the template.
        assertTrue(result.text().contains("\n        ssl: false\n        # Check the certificate.\n"), result.text());
        assertTrue(result.text().contains("\n        ssl-verify: true\n        properties: {}\n"), result.text());
        assertNull(result.warning());
    }

    @Test
    void withoutAnSslLineItGoesFirstInTheMysqlSection() {
        String old = "storage:\n  type: mysql\n  mysql:\n    host: db\n";

        ConfigUpgrade.SslVerifyUpgrade result = ConfigUpgrade.addSslVerify(old, SSL_TEMPLATE, false, "this server");

        assertTrue(result.text().startsWith("storage:\n  type: mysql\n  mysql:\n    # Check the certificate.\n"),
                result.text());
        assertTrue(result.text().endsWith("    ssl-verify: true\n    host: db\n"), result.text());
    }

    @Test
    void aFileThatHasTheKeyOrNoMysqlSectionIsLeftAlone() {
        String has = "storage:\n  mysql:\n    ssl: true\n    ssl-verify: true\n";
        assertEquals(has, ConfigUpgrade.addSslVerify(has, SSL_TEMPLATE, true, "x").text());
        assertNull(ConfigUpgrade.addSslVerify(has, SSL_TEMPLATE, true, "x").warning());

        String none = "storage:\n  type: sqlite\n";
        assertEquals(none, ConfigUpgrade.addSslVerify(none, SSL_TEMPLATE, false, "x").text());
        assertNull(ConfigUpgrade.addSslVerify(none, SSL_TEMPLATE, false, "x").warning());
    }

    @Test
    void sslOnInAFlowSectionCannotBePlacedAndIsLeftAlone() {
        String flow = "storage:\n  mysql: {host: db, ssl: true}\n";

        ConfigUpgrade.SslVerifyUpgrade result = ConfigUpgrade.addSslVerify(flow, SSL_TEMPLATE, true, "x");

        assertEquals(flow, result.text());
        assertFalse(result.placed(), "the caller then keeps the old config-version, so verification stays off");
        assertNull(result.warning(), "StorageSettings warns on every start instead");

        String flowStorage = "storage: {type: mysql, mysql: {ssl: \"yes\"}}\n";
        assertFalse(ConfigUpgrade.addSslVerify(flowStorage, SSL_TEMPLATE, true, "x").placed());
    }

    @Test
    void placedSaysWhetherTheFileNowHasTheKey() {
        assertTrue(ConfigUpgrade.addSslVerify("storage:\n  mysql:\n    ssl: true\n", SSL_TEMPLATE, true, "x").placed());
        assertTrue(ConfigUpgrade.addSslVerify("storage:\n  mysql:\n    ssl-verify: true\n", SSL_TEMPLATE, true, "x")
                .placed());
        assertFalse(ConfigUpgrade.addSslVerify("storage:\n  type: sqlite\n", SSL_TEMPLATE, false, "x").placed());
    }

    private static ConfigSource mysqlSsl(Object ssl) {
        return path -> path.equals("storage.mysql.ssl") ? ssl : null;
    }

    /** sslOn reads ssl with ConfigReader.bool, as the settings do: every spelling it takes as on. */
    @Test
    void sslIsOnForEverySpellingTheReaderTakesAsTrue() {
        for (Object on : List.of(true, "true", "TRUE", "True", "yes", "Yes", "YES", "on", "On", "ON", " true ")) {
            assertTrue(ConfigUpgrade.sslOn(mysqlSsl(on)), String.valueOf(on));
            assertTrue(new ConfigReader(mysqlSsl(on)).bool("storage.mysql.ssl", false), "the reader agrees: " + on);
        }
        for (Object off : java.util.Arrays.asList(false, "false", "no", "OFF", "maybe", 1, null)) {
            assertEquals(new ConfigReader(mysqlSsl(off)).bool("storage.mysql.ssl", false),
                    ConfigUpgrade.sslOn(mysqlSsl(off)), String.valueOf(off));
        }
    }

    @Test
    void keepsSslOnlyWhenTheUpgradeReadsBackAsItWas() {
        ConfigSource unverified = path -> switch (path) {
            case "storage.mysql.ssl" -> "on";
            case "storage.mysql.ssl-verify" -> false;
            default -> null;
        };
        ConfigSource verified = path -> path.equals("storage.mysql.ssl") ? "on" : null;
        assertTrue(ConfigUpgrade.keepsSsl(unverified, true));
        assertFalse(ConfigUpgrade.keepsSsl(verified, true), "no ssl-verify read back means the default, true");
        assertFalse(ConfigUpgrade.keepsSsl(unverified, false), "ssl itself changed");
        assertTrue(ConfigUpgrade.keepsSsl(path -> null, false));
    }

    @Test
    void theConfigVersionIsANumberOrTextThatIsOne() {
        assertEquals(3, new ConfigReader(path -> path.equals("config-version") ? 3 : null).configVersion());
        assertEquals(3, new ConfigReader(path -> path.equals("config-version") ? " 3" : null).configVersion());
        assertNull(new ConfigReader(path -> path.equals("config-version") ? "three" : null).configVersion());
        assertNull(new ConfigReader(path -> null).configVersion());
    }
}
