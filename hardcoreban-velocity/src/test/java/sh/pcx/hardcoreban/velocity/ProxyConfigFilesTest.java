package sh.pcx.hardcoreban.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.config.StorageType;

class ProxyConfigFilesTest {

    @TempDir
    Path dataFolder;

    static String template() throws IOException {
        try (InputStream in = ProxyConfigFilesTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void writesTheBundledFileOnFirstStartAndReadsItWithoutProblems() throws IOException {
        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.load(dataFolder, template());

        assertEquals(template(), Files.readString(dataFolder.resolve("config.yml")));
        assertEquals(java.util.List.of(), loaded.problems());
        ProxySettings settings = loaded.settings();
        assertEquals(Set.of("hardcore"), settings.hardcoreServers());
        assertEquals(StorageType.NONE, settings.storage().type());
        assertTrue(settings.failClosed());
        assertEquals(120_000, settings.staleAfterMs());
        assertEquals("<yellow>Ban expires in <time>", settings.subtitleBanned());
        assertEquals("hardcoreban_", settings.storage().tablePrefix());
    }

    @Test
    void readsAListOfHardcoreServersAndMysqlStorage() throws IOException {
        String edited = template()
                .replace("  - \"hardcore\"\n", "  - \"Hardcore\"\n  - \"uhc\"\n")
                .replace("type: \"none\"", "type: \"mysql\"")
                .replace("host: \"localhost\"", "host: \"db.example\"");
        Files.writeString(dataFolder.resolve("config.yml"), edited);

        ProxySettings settings = ProxyConfigFiles.load(dataFolder, template()).settings();
        assertEquals(Set.of("hardcore", "uhc"), settings.hardcoreServers());
        assertTrue(settings.isHardcoreServer("UHC"));
        assertFalse(settings.isHardcoreServer("lobby"));
        assertEquals(StorageType.MYSQL, settings.storage().type());
        assertEquals("db.example", settings.storage().host());
    }

    @Test
    void sqliteIsReportedAndTurnsProxyEnforcementOff() throws IOException {
        Files.writeString(dataFolder.resolve("config.yml"), template().replace("type: \"none\"", "type: \"sqlite\""));

        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.load(dataFolder, template());
        assertEquals(StorageType.NONE, loaded.settings().storage().type());
        assertTrue(loaded.problems().stream().anyMatch(p -> p.contains("sqlite")), loaded.problems().toString());
    }

    @Test
    void upgradesA11xConfigInPlaceWithABackup() throws IOException {
        String legacy = """
                # HardcoreBan Velocity Configuration
                hardcore-server: survival_hc
                database:
                  host: mysql.internal
                  port: 3307
                  database: mc
                  username: hcb
                  password: secret
                messages:
                  title-banned: "<red>Banned!"
                  subtitle-banned: "<yellow>Back in {time}"
                  chat-banned: "<red>Wait {time}."
                """;
        Path config = dataFolder.resolve("config.yml");
        Files.writeString(config, legacy);

        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.load(dataFolder, template());

        assertEquals(legacy, Files.readString(dataFolder.resolve("config.1.1.x-backup.yml")));
        String upgraded = Files.readString(config);
        assertTrue(upgraded.contains("config-version: " + ProxySettings.CONFIG_VERSION), upgraded);
        assertTrue(upgraded.contains("# Backend servers"), "comments of the 2.0 file are kept");
        ProxySettings settings = loaded.settings();
        assertEquals(Set.of("survival_hc"), settings.hardcoreServers());
        assertEquals(StorageType.MYSQL, settings.storage().type());
        assertEquals("mysql.internal", settings.storage().host());
        assertEquals(3307, settings.storage().port());
        assertEquals("mc", settings.storage().database());
        assertEquals("hcb", settings.storage().username());
        assertEquals("secret", settings.storage().password());
        assertFalse(settings.storage().ssl(), "1.1.x connected without TLS");
        assertEquals("<red>Banned!", settings.titleBanned());
        assertEquals("<yellow>Back in {time}", settings.subtitleBanned());
        assertTrue(loaded.notices().stream().anyMatch(n -> n.contains("Upgraded config.yml")));

        // The second start reads the upgraded file as it is.
        ProxyConfigFiles.Loaded again = ProxyConfigFiles.load(dataFolder, template());
        assertEquals(settings, again.settings());
        assertTrue(again.notices().isEmpty());
    }

    @Test
    void brokenYamlIsAnError() throws IOException {
        Files.writeString(dataFolder.resolve("config.yml"), "hardcore-servers: [unclosed\n");
        IOException error = assertThrows(IOException.class, () -> ProxyConfigFiles.load(dataFolder, template()));
        assertTrue(error.getMessage().startsWith("config.yml is not valid YAML"), error.getMessage());
    }

    @Test
    void atStartupABrokenFileFallsBackToTheLastOneThatLoaded() throws IOException {
        Path config = dataFolder.resolve("config.yml");
        ProxyConfigFiles.load(dataFolder, template());
        Files.writeString(config, Files.readString(config).replace("  - \"hardcore\"", "  - \"hc1\""));
        ProxyConfigFiles.load(dataFolder, template());
        Files.writeString(config, "hardcore-servers: [unclosed\n");

        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.loadForStartup(dataFolder, template());

        assertTrue(loaded.storageKnown());
        assertEquals(Set.of("hc1"), loaded.settings().hardcoreServers());
        assertTrue(loaded.fallback().contains(ProxyConfigFiles.LAST_GOOD), loaded.fallback());
    }

    @Test
    void atStartupABrokenFileWithoutAnEarlierOneFailsClosed() throws IOException {
        Files.writeString(dataFolder.resolve("config.yml"), "fail-closed: false\nhardcore-servers: [unclosed\n");

        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.loadForStartup(dataFolder, template());

        assertFalse(loaded.storageKnown(), "no database may be opened on stand-in settings");
        assertTrue(loaded.settings().failClosed());
        assertEquals(Set.of("hardcore"), loaded.settings().hardcoreServers());
        assertTrue(loaded.fallback().contains("REFUSED"), loaded.fallback());
    }

    static String bundled(String name) throws IOException {
        try (InputStream in = ProxyConfigFilesTest.class.getClassLoader().getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The bundled ssl-verify key with its comment, set to {@code value}, as the upgrade adds it. */
    private static String sslVerifyBlock(String value) throws IOException {
        String config = template();
        int start = config.indexOf("    # With ssl: also check");
        int end = config.indexOf("ssl-verify: true\n") + "ssl-verify: ".length();
        return config.substring(start, end) + value + "\n";
    }

    /** A proxy config.yml as 2.1.1 wrote it, with ssl: true, keeps connecting unverified and is warned about once. */
    @Test
    void aConfigFrom211WithSslOnGetsSslVerifyFalseAndOneWarning() throws IOException {
        String edited = bundled("upgrade/config-2.1.1.yml").replace("type: \"none\"", "type: \"mysql\"")
                .replace("    ssl: false\n", "    ssl: true\n");
        Files.writeString(dataFolder.resolve("config.yml"), edited);

        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.load(dataFolder, template());

        assertEquals(edited, Files.readString(dataFolder.resolve("config.v2-backup.yml")));
        String expected = edited.replace("config-version: 2", "config-version: " + ProxySettings.CONFIG_VERSION)
                .replace("    ssl: true\n", "    ssl: true\n" + sslVerifyBlock("false"));
        assertEquals(expected, Files.readString(dataFolder.resolve("config.yml")));
        assertTrue(loaded.settings().storage().ssl());
        assertFalse(loaded.settings().storage().sslVerify(), "connects as 2.1.1 did");
        assertEquals(1, loaded.problems().size(), loaded.problems().toString());
        assertTrue(loaded.problems().get(0).contains("between this proxy and the database"), loaded.problems().get(0));

        ProxyConfigFiles.Loaded second = ProxyConfigFiles.load(dataFolder, template());
        assertEquals(java.util.List.of(), second.problems(), "the warning is shown once");
        assertEquals(java.util.List.of(), second.notices());
        assertFalse(second.settings().storage().sslVerify());
    }

    /** A proxy config.yml as 2.1.1 wrote it, with ssl off, becomes the bundled 2.1.2 file. */
    @Test
    void aConfigFrom211WithSslOffGainsTheDefault() throws IOException {
        Files.writeString(dataFolder.resolve("config.yml"), bundled("upgrade/config-2.1.1.yml"));

        ProxyConfigFiles.Loaded loaded = ProxyConfigFiles.load(dataFolder, template());

        assertEquals(template(), Files.readString(dataFolder.resolve("config.yml")));
        assertEquals(java.util.List.of(), loaded.problems());
        assertTrue(loaded.settings().storage().sslVerify());
    }
}
