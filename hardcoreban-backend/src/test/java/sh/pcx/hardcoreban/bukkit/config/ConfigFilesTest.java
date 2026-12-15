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
        // A new install says ssl-verify: true in its file, so switching ssl on is verified.
        assertTrue(Files.readString(folder().resolve("config.yml")).contains("\n    ssl-verify: true\n"));
        assertTrue(settings.storage().sslVerify());
    }

    @Test
    void legacyConfigIsUpgradedInPlaceWithABackup() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), LEGACY_CONFIG);

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        Path backup = folder().resolve("config.1.1.x-backup.yml");
        assertEquals(LEGACY_CONFIG, Files.readString(backup));
        String upgraded = Files.readString(folder().resolve("config.yml"));
        assertTrue(upgraded.contains("config-version: " + PaperSettings.CONFIG_VERSION));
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

    /** A config.yml as 2.0.0 wrote it, with an admin's edits, gains the service section. */
    @Test
    void aConfigFrom200GainsTheServiceSectionAndKeepsEverythingElse() throws IOException {
        String released = bundled("upgrade/config-2.0.0.yml");
        String edited = released.replace("ban-duration: \"24h\"", "ban-duration: \"3d\" # three days")
                .replace("ranks: {}", "ranks:\n  vip:\n    ban-duration: \"1h\"")
                .replace("debug: false", "debug: true");
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), edited);

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(edited, Files.readString(folder().resolve("config.v2-backup.yml")));
        String upgraded = Files.readString(folder().resolve("config.yml"));
        String expected = edited.replace("config-version: 2", "config-version: " + PaperSettings.CONFIG_VERSION)
                .replace("debug: true\n\n", "debug: true\n\n" + serviceSection() + "\n")
                .replace("    ssl: false\n", "    ssl: false\n" + sslVerifyBlock("true"));
        assertEquals(expected, upgraded, "only the version and the new keys change");
        assertTrue(loaded.notices().stream().anyMatch(n -> n.contains("config.v2-backup.yml")), loaded.notices().toString());
        assertEquals(List.of(), loaded.problems());
        assertTrue(loaded.settings().service().checks());
        assertTrue(loaded.settings().debug());
        assertEquals(BanDuration.of(Duration.ofDays(3)), loaded.settings().banDuration());
        assertEquals("vip", loaded.settings().ranks().get(0).name());

        ConfigFiles.Loaded second = ConfigFiles.load(folder(), ConfigFilesTest::bundled);
        assertEquals(List.of(), second.notices(), "upgraded once");
        assertFalse(Files.exists(folder().resolve("config.v2-backup-1.yml")));
    }

    /** The bundled ssl-verify key with its comment, set to {@code value}, as the upgrade adds it. */
    private static String sslVerifyBlock(String value) throws IOException {
        String config = bundled("config.yml");
        int start = config.indexOf("    # With ssl: also check");
        int end = config.indexOf("ssl-verify: true\n") + "ssl-verify: ".length();
        return config.substring(start, end) + value + "\n";
    }

    /** A config.yml as 2.1.1 wrote it, with ssl: true, keeps connecting unverified and is warned about once. */
    @Test
    void aConfigFrom211WithSslOnGetsSslVerifyFalseAndOneWarning() throws IOException {
        String released = bundled("upgrade/config-2.1.1.yml");
        String edited = released.replace("type: \"sqlite\"", "type: \"mysql\"")
                .replace("    ssl: false\n", "    ssl: true\n");
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), edited);

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(edited, Files.readString(folder().resolve("config.v3-backup.yml")));
        String expected = edited.replace("config-version: 3", "config-version: " + PaperSettings.CONFIG_VERSION)
                .replace("    ssl: true\n", "    ssl: true\n" + sslVerifyBlock("false"));
        assertEquals(expected, Files.readString(folder().resolve("config.yml")), "only the version and ssl-verify change");
        assertTrue(loaded.settings().storage().ssl());
        assertFalse(loaded.settings().storage().sslVerify(), "connects as 2.1.1 did");
        assertEquals(1, loaded.problems().size(), loaded.problems().toString());
        assertTrue(loaded.problems().get(0).contains("certificate is NOT checked"), loaded.problems().get(0));
        assertTrue(loaded.notices().stream().anyMatch(n -> n.contains("config.v3-backup.yml")), loaded.notices().toString());

        ConfigFiles.Loaded second = ConfigFiles.load(folder(), ConfigFilesTest::bundled);
        assertEquals(List.of(), second.problems(), "the warning is shown once");
        assertEquals(List.of(), second.notices());
        assertFalse(second.settings().storage().sslVerify());
    }

    /** A config.yml as 2.1.1 wrote it, with ssl off, gains ssl-verify at its default without a warning. */
    @Test
    void aConfigFrom211WithSslOffGainsTheDefault() throws IOException {
        String released = bundled("upgrade/config-2.1.1.yml");
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), released);

        ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

        assertEquals(bundled("config.yml"), Files.readString(folder().resolve("config.yml")),
                "the 2.1.1 file upgraded is the 2.1.2 file");
        assertEquals(List.of(), loaded.problems());
        assertTrue(loaded.settings().storage().sslVerify());
    }

    /** A 2.1.1 config.yml on MySQL with {@code ssl:} written as {@code value}. */
    private static String config211WithSsl(String value) throws IOException {
        return bundled("upgrade/config-2.1.1.yml").replace("type: \"sqlite\"", "type: \"mysql\"")
                .replace("    ssl: false\n", "    ssl: " + value + "\n");
    }

    /**
     * Every spelling of ssl on that the settings reader accepts, quoted or not, is migrated to
     * ssl-verify: false with the warning: verification is never switched on by the upgrade.
     */
    @Test
    void sslOnInAnySpellingTheReaderTakesGetsSslVerifyFalse() throws IOException {
        for (String value : List.of("\"true\"", "'TRUE'", "\"yes\"", "\"On\"", "yes", "on", "True")) {
            Path folder = plugins.resolve("spelling-" + Math.abs(value.hashCode()));
            Files.createDirectories(folder);
            Files.writeString(folder.resolve("config.yml"), config211WithSsl(value));

            ConfigFiles.Loaded loaded = ConfigFiles.load(folder, ConfigFilesTest::bundled);

            assertTrue(loaded.settings().storage().ssl(), value);
            assertFalse(loaded.settings().storage().sslVerify(), "connects as 2.1.1 did: " + value);
            assertTrue(Files.readString(folder.resolve("config.yml")).contains("    ssl-verify: false\n"), value);
            assertEquals(1, loaded.problems().size(), value + ": " + loaded.problems());
            assertTrue(loaded.problems().get(0).contains("certificate is NOT checked"), loaded.problems().get(0));
        }
    }

    /**
     * A mysql section in flow style cannot take the new line: the file is left as it was, at
     * config-version 3, and connects unverified as before, saying so on every start.
     */
    @Test
    void aFlowStyleMysqlSectionWithSslOnIsLeftAtTheOldVersionAndStaysUnverified() throws IOException {
        String released = bundled("upgrade/config-2.1.1.yml").replace("type: \"sqlite\"", "type: \"mysql\"");
        int start = released.indexOf("  mysql:\n");
        int end = released.indexOf("\n  pool:", start);
        String flow = released.substring(0, start)
                + "  mysql: {host: \"db.example\", port: 3306, database: \"mc\", username: \"hcb\", password: \"\", "
                + "ssl: \"true\"}" + released.substring(end);
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("config.yml"), flow);

        for (int start2 = 0; start2 < 2; start2++) {
            ConfigFiles.Loaded loaded = ConfigFiles.load(folder(), ConfigFilesTest::bundled);

            assertEquals(flow, Files.readString(folder().resolve("config.yml")), "left as it was");
            assertFalse(Files.exists(folder().resolve("config.v3-backup.yml")), "nothing was rewritten");
            assertEquals("db.example", loaded.settings().storage().host());
            assertTrue(loaded.settings().storage().ssl());
            assertFalse(loaded.settings().storage().sslVerify(), "verification stays off");
            assertTrue(loaded.problems().stream().anyMatch(p -> p.contains("predates storage.mysql.ssl-verify")),
                    loaded.problems().toString());
        }
    }

    /**
     * config.yml cannot be used on the first start after the upgrade: the last-good copy 2.1.1
     * saved (config-version 3, ssl on, no ssl-verify) is used, and it connects unverified.
     */
    @Test
    void aBrokenConfigFallsBackToThe211LastGoodCopyUnverified() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve(ConfigFiles.LAST_GOOD), config211WithSsl("\"yes\""));
        Files.writeString(folder().resolve("config.yml"), "storage: [unclosed\n");

        ConfigFiles.Loaded loaded = ConfigFiles.loadForStartup(folder(), ConfigFilesTest::bundled);

        assertTrue(loaded.fallback().contains(ConfigFiles.LAST_GOOD), loaded.fallback());
        assertTrue(loaded.storageKnown());
        assertTrue(loaded.settings().storage().ssl());
        assertFalse(loaded.settings().storage().sslVerify(), "the old copy never switches verification on");
        assertTrue(loaded.problems().stream().anyMatch(p -> p.contains("certificate is NOT checked")),
                loaded.problems().toString());
    }

    /** The same when config.yml reads but cannot be rewritten (the folder is read-only). */
    @Test
    void aConfigThatCannotBeRewrittenFallsBackToTheLastGoodCopyUnverified() throws IOException {
        Files.createDirectories(folder());
        Files.writeString(folder().resolve(ConfigFiles.LAST_GOOD), config211WithSsl("true"));
        Files.writeString(folder().resolve("config.yml"), config211WithSsl("true"));
        Files.writeString(folder().resolve("messages.yml"), bundled("messages.yml"));
        java.io.File dir = folder().toFile();
        org.junit.jupiter.api.Assumptions.assumeTrue(dir.setWritable(false) && !Files.isWritable(folder()),
                "the folder cannot be made read-only here (root?)");
        try {
            ConfigFiles.Loaded loaded = ConfigFiles.loadForStartup(folder(), ConfigFilesTest::bundled);

            assertTrue(loaded.fallback() != null && loaded.fallback().contains(ConfigFiles.LAST_GOOD),
                    String.valueOf(loaded.fallback()));
            assertTrue(loaded.settings().storage().ssl());
            assertFalse(loaded.settings().storage().sslVerify());
        } finally {
            dir.setWritable(true);
        }
    }

    /** A config already at config-version 4 keeps what it says. */
    @Test
    void aConfigAtTheNewVersionKeepsWhatItSays() throws IOException {
        for (String value : List.of("true", "false")) {
            Path folder = plugins.resolve("v4-" + value);
            Files.createDirectories(folder);
            String config = bundled("config.yml").replace("type: \"sqlite\"", "type: \"mysql\"")
                    .replace("    ssl: false\n", "    ssl: true\n")
                    .replace("    ssl-verify: true\n", "    ssl-verify: " + value + "\n");
            Files.writeString(folder.resolve("config.yml"), config);

            ConfigFiles.Loaded loaded = ConfigFiles.load(folder, ConfigFilesTest::bundled);

            assertEquals(config, Files.readString(folder.resolve("config.yml")));
            assertEquals(Boolean.parseBoolean(value), loaded.settings().storage().sslVerify());
            assertEquals(List.of(), loaded.problems());
        }
    }

    /** The bundled service section with its comment, as the upgrade copies it. */
    private static String serviceSection() throws IOException {
        String config = bundled("config.yml");
        int start = config.indexOf("# The PCX service (api.pcx.sh)");
        int end = config.indexOf("\n\n", config.indexOf("\nservice:"));
        return config.substring(start, end + 1);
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
