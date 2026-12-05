package sh.pcx.hardcoreban.bukkit.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.StorageType;
import sh.pcx.hardcoreban.common.time.BanDuration;

class ConfigFilesTest {

    @TempDir
    Path plugins;

    private static final String LEGACY_CONFIG = """
            ban-duration:
              unit: "hours"
              amount: 720
            hardcore-world: "survival"
            affect-all-worlds: false
            reset-gamemode: "ADVENTURE"
            set-spectator-on-death: false
            kick-delay-ticks: 40
            check-interval: 60
            database:
              host: db.example
              port: 3307
              database: mc
              username: hcb
              password: secret
            log-level: "FINE"
            messages:
              death-ban: "<red>Dead for {time}!"
              join-banned: "<red>Still banned: {time}"
            """;

    static String bundled(String name) throws IOException {
        try (InputStream in = ConfigFilesTest.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException(name + " not on the test classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Path folder() {
        return plugins.resolve("HardcoreBan");
    }

    @Test
    void firstStartWritesTheBundledFilesAndReadsTheirDefaults() throws IOException {
        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(bundled("config.yml"), Files.readString(folder().resolve("config.yml")));
        assertEquals(bundled("messages.yml"), Files.readString(folder().resolve("messages.yml")));
        assertEquals(List.of(), loaded.problems(), "the bundled config must validate cleanly");
        assertEquals(List.of(), loaded.notices());

        PaperSettings settings = loaded.settings();
        assertEquals(BanDuration.of(Duration.ofHours(24)), settings.banDuration());
        assertTrue(settings.worlds().matches("world_nether"), "dimensions are included by default");
        assertFalse(settings.worlds().matches("lobby"));
        assertTrue(settings.setSpectator());
        assertEquals(60, settings.kickDelayTicks());
        assertEquals("SURVIVAL", settings.resetGameMode());
        assertTrue(settings.failClosed());
        assertEquals(StorageType.SQLITE, settings.storage().type());
        assertEquals("hardcoreban_", settings.storage().tablePrefix());
        assertTrue(loaded.messages().get("death-ban").contains("<time>"));
    }

    @Test
    void bundledConfigDeclaresTheCurrentVersion() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(bundled("config.yml"));
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            throw new AssertionError(e);
        }
        assertEquals(PaperSettings.CONFIG_VERSION, yaml.getInt("config-version"));
    }

    @Test
    void legacyConfigIsUpgradedInPlaceWithABackup() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), LEGACY_CONFIG);

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        Path backup = folder().resolve("config.1.1.x-backup.yml");
        assertEquals(LEGACY_CONFIG, Files.readString(backup));
        String upgraded = Files.readString(folder().resolve("config.yml"));
        assertTrue(upgraded.contains("config-version: 2"));
        assertTrue(upgraded.contains("# How long a death in a hardcore world bans the player."),
                "the 2.0 comments are kept");

        PaperSettings settings = loaded.settings();
        assertEquals(BanDuration.of(Duration.ofDays(30)), settings.banDuration(), "720 hours, no int overflow");
        assertTrue(settings.worlds().matches("survival"));
        assertTrue(settings.worlds().matches("survival_nether"));
        assertFalse(settings.worlds().matches("world"));
        assertEquals("ADVENTURE", settings.resetGameMode());
        assertFalse(settings.setSpectator());
        assertEquals(40, settings.kickDelayTicks());
        assertTrue(settings.debug());
        assertEquals(StorageType.MYSQL, settings.storage().type());
        assertEquals("db.example", settings.storage().host());
        assertEquals(3307, settings.storage().port());
        assertEquals("secret", settings.storage().password());
        assertFalse(settings.storage().ssl(), "1.1.x connected without TLS");
        assertEquals(List.of(), loaded.problems());
        assertTrue(loaded.notices().stream().anyMatch(n -> n.contains("config.1.1.x-backup.yml")));

        assertEquals("<red>Dead for <time>!", loaded.messages().get("death-ban"));
        assertEquals("<red>Still banned: <time>", loaded.messages().get("join-banned"));
        assertTrue(Files.readString(folder().resolve("messages.yml")).contains("\"<red>Dead for <time>!\""));
    }

    @Test
    void upgradedConfigIsNotUpgradedAgain() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), LEGACY_CONFIG);
        ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        ConfigFiles.Loaded second = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(List.of(), second.notices());
        assertFalse(Files.exists(folder().resolve("config.1.1.x-backup-1.yml")));
        assertEquals(StorageType.MYSQL, second.settings().storage().type());
    }

    @Test
    void configFromThe1xDataFolderIsCopiedAndUpgraded() throws IOException {
        Path legacyFolder = plugins.resolve(ConfigFiles.LEGACY_FOLDER);
        Files.createDirectories(legacyFolder);
        Files.writeString(legacyFolder.resolve("config.yml"), LEGACY_CONFIG);

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(StorageType.MYSQL, loaded.settings().storage().type());
        assertEquals(LEGACY_CONFIG, Files.readString(legacyFolder.resolve("config.yml")), "left untouched");
        assertTrue(loaded.notices().get(0).contains(ConfigFiles.LEGACY_FOLDER));
    }

    @Test
    void badValuesAreReportedAndReplacedByDefaults() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), bundled("config.yml")
                .replace("ban-duration: \"24h\"", "ban-duration: \"soon\"")
                .replace("kick-delay-ticks: 60", "kick-delay-ticks: -5"));

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(BanDuration.of(Duration.ofHours(24)), loaded.settings().banDuration());
        assertEquals(60, loaded.settings().kickDelayTicks());
        assertEquals(2, loaded.problems().size(), loaded.problems().toString());
    }

    @Test
    void invalidYamlIsAnError() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), "ban-duration: [unclosed\n");

        IOException error = assertThrows(IOException.class, () -> ConfigFiles.load(folder(), ConfigFilesTest::bundled));
        assertTrue(error.getMessage().startsWith("config.yml is not valid YAML"), error.getMessage());
    }
}
