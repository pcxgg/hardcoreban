package sh.pcx.hardcoreban.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SettingsTest {

    /** Builds a nested map from dotted keys, like a YAML parser would. */
    static MapConfigSource source(Object... pairs) {
        Map<String, Object> root = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            String[] parts = ((String) pairs[i]).split("\\.");
            Map<String, Object> node = root;
            for (int p = 0; p < parts.length - 1; p++) {
                @SuppressWarnings("unchecked")
                Map<String, Object> child = (Map<String, Object>) node.computeIfAbsent(parts[p], k -> new HashMap<>());
                node = child;
            }
            node.put(parts[parts.length - 1], pairs[i + 1]);
        }
        return new MapConfigSource(root);
    }

    @Test
    void emptyConfigGivesDefaultsWithoutProblems() {
        ConfigReader reader = new ConfigReader(source());
        PaperSettings settings = PaperSettings.read(reader);
        assertEquals(Duration.ofHours(24).toMillis(), settings.banDuration().toMillis());
        assertTrue(settings.worlds().matches("world_nether"));
        assertTrue(settings.setSpectator());
        assertEquals(60, settings.kickDelayTicks());
        assertEquals("SURVIVAL", settings.resetGameMode());
        assertTrue(settings.failClosed());
        assertEquals(StorageType.SQLITE, settings.storage().type());
        assertEquals("hardcoreban_", settings.storage().tablePrefix());
        assertEquals(2, settings.storage().poolSize());
        assertFalse(settings.storage().ssl());
        // Verified whenever ssl is switched on, unless the file says otherwise.
        assertTrue(settings.storage().sslVerify());
        assertTrue(settings.adminGui().enabled());
        assertTrue(settings.stats().enabled());
        assertEquals(List.of(), reader.problems());
    }

    @Test
    void aLanguageIsAnyWellFormedCodeInLowerCase() {
        ConfigReader reader = new ConfigReader(source("language", "PT_BR"));
        assertEquals("pt_br", PaperSettings.read(reader).language());
        assertEquals(List.of(), reader.problems());
        ConfigReader evil = new ConfigReader(source("language", "../../evil"));
        assertEquals("en", PaperSettings.read(evil).language());
        assertTrue(evil.problems().get(0).startsWith("language: '../../evil' is not a language code"),
                evil.problems().toString());
    }

    @Test
    void thePcxServiceIsOnByDefault() {
        ConfigReader reader = new ConfigReader(source());
        ServiceSettings service = PaperSettings.read(reader).service();
        assertEquals(ServiceSettings.DEFAULTS, service);
        assertTrue(service.checks());
        assertEquals(List.of(), reader.problems());
    }

    @Test
    void thePcxServiceCanBeSwitchedOffAtOnce() {
        ServiceSettings service = PaperSettings.read(new ConfigReader(source("service.enabled", false))).service();
        assertFalse(service.checks());
        assertFalse(service.updates());
        assertFalse(service.changelog());
        assertFalse(service.languages());
        assertFalse(service.reports());
    }

    @Test
    void eachPartOfThePcxServiceHasItsOwnSwitchUnderTheMasterSwitch() {
        ServiceSettings service = PaperSettings.read(new ConfigReader(source("service.updates", false,
                "service.reports", "off"))).service();
        assertFalse(service.updates());
        assertFalse(service.reports());
        assertTrue(service.announcements());
        assertTrue(service.languages());
        assertTrue(service.checks(), "announcements and compatibility still need the check");

        ServiceSettings none = PaperSettings.read(new ConfigReader(source("service.updates", false,
                "service.announcements", false, "service.compatibility", false))).service();
        assertFalse(none.checks(), "nothing to fetch, so no request at start-up");
        assertTrue(none.changelog(), "the changelog command still asks when an admin runs it");

        ConfigReader reader = new ConfigReader(source("service.updates", "sometimes"));
        assertTrue(PaperSettings.read(reader).service().updates());
        assertEquals(List.of("service.updates: 'sometimes' is not true or false, using true"), reader.problems());
    }

    @Test
    void theAdminGuiAndStatsCanBeSwitchedOff() {
        ConfigReader reader = new ConfigReader(source("admin-gui.enabled", false, "stats.enabled", "off"));
        PaperSettings settings = PaperSettings.read(reader);
        assertFalse(settings.adminGui().enabled());
        assertEquals(List.of(3_600_000L, 86_400_000L), settings.adminGui().stepsMs());
        assertFalse(settings.stats().enabled());
        assertEquals(List.of(), reader.problems());
    }

    /** One typo must not take the plugin down; it is reported once and the default used. */
    @Test
    void badValuesFallBackAndAreReported() {
        ConfigReader reader = new ConfigReader(source(
                "ban-duration", "forty days",
                "death.kick-delay-ticks", "soon",
                "death.set-spectator", "maybe",
                "reset-gamemode", "spectator",
                "storage.type", "postgres",
                "storage.table-prefix", "bad prefix;",
                "storage.pool.maximum-size", 500));
        PaperSettings settings = PaperSettings.read(reader);
        assertEquals(Duration.ofHours(24).toMillis(), settings.banDuration().toMillis());
        assertEquals(60, settings.kickDelayTicks());
        assertTrue(settings.setSpectator());
        assertEquals("SURVIVAL", settings.resetGameMode());
        assertEquals(StorageType.SQLITE, settings.storage().type());
        assertEquals("hardcoreban_", settings.storage().tablePrefix());
        assertEquals(2, settings.storage().poolSize());
        assertEquals(7, reader.problems().size(), reader.problems().toString());
    }

    @Test
    void readsLongDurationsWorldListsAndMysql() {
        ConfigReader reader = new ConfigReader(source(
                "config-version", 99,
                "ban-duration", "30d",
                "worlds.hardcore-worlds", List.of("hc", "hc2"),
                "worlds.include-dimensions", false,
                "storage.type", "mariadb",
                "storage.mysql.host", "db.example",
                "storage.mysql.ssl", true,
                "storage.mysql.password", "hunter2",
                "storage.mysql.properties", Map.of("serverTimezone", "UTC"),
                "storage.table-prefix", "hcb_"));
        PaperSettings settings = PaperSettings.read(reader);
        assertEquals(Duration.ofDays(30).toMillis(), settings.banDuration().toMillis());
        assertTrue(settings.worlds().matches("hc2"));
        assertFalse(settings.worlds().matches("hc_nether"));
        StorageSettings storage = settings.storage();
        assertEquals(StorageType.MYSQL, storage.type());
        assertTrue(storage.ssl());
        assertTrue(storage.sslVerify());
        assertTrue(storage.describe().contains("TLS verified"), storage.describe());
        assertEquals(Map.of("serverTimezone", "UTC"), storage.properties());
        assertEquals("hcb_active_bans", storage.table("active_bans"));
        assertFalse(storage.describe().contains("hunter2"));
        assertEquals(List.of(), reader.problems());
    }

    @Test
    void aFileWithNoVersionThatHadSslOnKeepsItsUnverifiedConnection() {
        // A 2.1.1 config.yml whose config-version line was removed or mangled by hand.
        for (Object version : new Object[] {null, "three", ""}) {
            java.util.Map<String, Object> values = new java.util.HashMap<>();
            values.put("storage.type", "mysql");
            values.put("storage.mysql.ssl", true);
            if (version != null) {
                values.put("config-version", version);
            }
            ConfigReader reader = new ConfigReader(values::get);
            StorageSettings storage = PaperSettings.read(reader).storage();
            assertTrue(storage.ssl());
            assertFalse(storage.sslVerify(), "version " + version);
            assertTrue(reader.problems().stream().anyMatch(line -> line.contains("ssl-verify")), "warned: " + version);
        }
    }

    @Test
    void aCurrentFileWithSslOnIsVerifiedByDefault() {
        java.util.Map<String, Object> values = new java.util.HashMap<>();
        values.put("config-version", 99);
        values.put("storage.type", "mysql");
        values.put("storage.mysql.ssl", true);
        assertTrue(PaperSettings.read(new ConfigReader(values::get)).storage().sslVerify());
    }

    @Test
    void sslVerifyFalseIsReadAndShownAsUnverified() {
        ConfigReader reader = new ConfigReader(source(
                "storage.type", "mysql",
                "storage.mysql.ssl", true,
                "storage.mysql.ssl-verify", false));
        StorageSettings storage = PaperSettings.read(reader).storage();
        assertTrue(storage.ssl());
        assertFalse(storage.sslVerify());
        assertTrue(storage.describe().contains("TLS NOT verified"), storage.describe());
        assertEquals(List.of(), reader.problems());
    }

    /**
     * A file from before ssl-verify (one the upgrade could not rewrite, or an old last-good copy)
     * connects unverified when ssl is on, in every spelling the reader takes, and says so.
     */
    @Test
    void aFileThatPredatesSslVerifyWithSslOnStaysUnverifiedAndSaysSo() {
        for (Object on : List.of(true, "true", "Yes", "ON")) {
            ConfigReader reader = new ConfigReader(source(
                    "config-version", 3,
                    "storage.type", "mysql",
                    "storage.mysql.ssl", on));
            StorageSettings storage = PaperSettings.read(reader).storage();
            assertTrue(storage.ssl(), String.valueOf(on));
            assertFalse(storage.sslVerify(), "verification is never switched on by the upgrade: " + on);
            assertEquals(1, reader.problems().size(), reader.problems().toString());
            assertTrue(reader.problems().get(0).contains("certificate is NOT checked"), reader.problems().get(0));
        }
        ConfigReader quoted = new ConfigReader(source("config-version", "2", "storage.mysql.ssl", "true"));
        assertFalse(ProxySettings.read(quoted).storage().sslVerify(), "the proxy's version before ssl-verify is 2");

        ConfigReader off = new ConfigReader(source("config-version", 3, "storage.mysql.ssl", false));
        assertFalse(PaperSettings.read(off).storage().ssl());
        assertEquals(List.of(), off.problems(), "nothing to say with ssl off");

        ConfigReader explicit = new ConfigReader(source(
                "config-version", 3, "storage.mysql.ssl", true, "storage.mysql.ssl-verify", true));
        assertTrue(PaperSettings.read(explicit).storage().sslVerify(), "what the file says");
        assertEquals(List.of(), explicit.problems());
    }

    /** A file at the version that has ssl-verify keeps what it says; without the key, the default. */
    @Test
    void aFileAtTheNewVersionKeepsWhatItSays() {
        for (boolean value : new boolean[] {true, false}) {
            ConfigReader reader = new ConfigReader(source("config-version", PaperSettings.CONFIG_VERSION,
                    "storage.mysql.ssl", true, "storage.mysql.ssl-verify", value));
            assertEquals(value, PaperSettings.read(reader).storage().sslVerify());
            assertEquals(List.of(), reader.problems());
        }
        ConfigReader missing = new ConfigReader(source("config-version", PaperSettings.CONFIG_VERSION,
                "storage.mysql.ssl", true));
        assertTrue(PaperSettings.read(missing).storage().sslVerify());
        ConfigReader proxy = new ConfigReader(source("config-version", ProxySettings.CONFIG_VERSION,
                "storage.mysql.ssl", true));
        assertTrue(ProxySettings.read(proxy).storage().sslVerify());
    }

    @Test
    void noWorldsIsReported() {
        ConfigReader reader = new ConfigReader(source("worlds.hardcore-worlds", List.of()));
        PaperSettings.read(reader);
        assertEquals(1, reader.problems().size());
    }

    @Test
    void proxyRejectsSqliteAndClampsStaleness() {
        ConfigReader reader = new ConfigReader(source(
                "hardcore-servers", List.of("Hardcore"),
                "storage.type", "sqlite",
                "stale-after", "5s"));
        ProxySettings settings = ProxySettings.read(reader);
        assertEquals(StorageType.NONE, settings.storage().type());
        assertTrue(settings.isHardcoreServer("hardcore"));
        assertFalse(settings.isHardcoreServer("lobby"));
        assertEquals(20_000, settings.staleAfterMs());
        assertEquals(2, reader.problems().size(), reader.problems().toString());
    }

    @Test
    void proxyWithMysql() {
        ConfigReader reader = new ConfigReader(source(
                "hardcore-servers", "hc",
                "storage.type", "mysql",
                "storage.refresh-interval-seconds", 5));
        ProxySettings settings = ProxySettings.read(reader);
        assertEquals(StorageType.MYSQL, settings.storage().type());
        assertEquals(5_000, settings.storage().refreshIntervalMs());
        assertEquals(120_000, settings.staleAfterMs());
        assertTrue(settings.failClosed());
        assertEquals(List.of(), reader.problems());
    }

    @Test
    void readerAcceptsYamlishBooleans() {
        ConfigReader reader = new ConfigReader(source("a", "yes", "b", "off", "c", 3.0, "d", 3.5));
        assertTrue(reader.bool("a", false));
        assertFalse(reader.bool("b", true));
        assertEquals(3, reader.integer("c", 1, 0, 10));
        assertEquals(1, reader.integer("d", 1, 0, 10));
        assertEquals(1, reader.problems().size());
    }

    @Test
    void spectatorModeIsOffByDefaultAndReadsItsRestorePlace() {
        PaperSettings defaults = PaperSettings.read(new ConfigReader(source()));
        assertFalse(defaults.spectatorMode().enabled());
        assertEquals(SpectatorSettings.RestoreAt.DEATH, defaults.spectatorMode().restoreAt());

        ConfigReader reader = new ConfigReader(source(
                "spectator-mode.enabled", true,
                "spectator-mode.restore-at", "Location",
                "spectator-mode.location", "lobby 10.5 64 -3 90 0"));
        SpectatorSettings spectator = PaperSettings.read(reader).spectatorMode();
        assertTrue(spectator.enabled());
        assertEquals(SpectatorSettings.RestoreAt.LOCATION, spectator.restoreAt());
        assertEquals(new SpectatorSettings.Place("lobby", 10.5, 64, -3, 90, 0), spectator.location());
        assertEquals(List.of(), reader.problems());
    }

    @Test
    void badSpectatorRestorePlacesFallBack() {
        ConfigReader reader = new ConfigReader(source("spectator-mode.restore-at", "home"));
        assertEquals(SpectatorSettings.RestoreAt.DEATH, PaperSettings.read(reader).spectatorMode().restoreAt());
        assertEquals(1, reader.problems().size());

        reader = new ConfigReader(source("spectator-mode.restore-at", "location",
                "spectator-mode.location", "world 1 two 3"));
        SpectatorSettings spectator = PaperSettings.read(reader).spectatorMode();
        assertEquals(SpectatorSettings.RestoreAt.SPAWN, spectator.restoreAt());
        assertTrue(reader.problems().get(0).startsWith("spectator-mode.location:"), reader.problems().toString());
    }

    @Test
    void reviveItemDefaultsAndRecipeValidation() {
        ReviveSettings defaults = PaperSettings.read(new ConfigReader(source())).revive();
        assertFalse(defaults.itemEnabled());
        assertFalse(defaults.recipeEnabled());
        assertEquals("NETHER_STAR", defaults.material());
        assertEquals(List.of("GDG", "DTD", "GDG"), defaults.shape());

        ConfigReader reader = new ConfigReader(source(
                "revive.item.enabled", true,
                "revive.item.material", "totem_of_undying",
                "revive.item.xp-cost", 10,
                "revive.item.recipe.enabled", true,
                "revive.item.recipe.shape", List.of("AB", "BA"),
                "revive.item.recipe.ingredients", Map.of("A", "diamond", "B", "emerald")));
        ReviveSettings revive = PaperSettings.read(reader).revive();
        assertEquals(List.of(), reader.problems());
        assertTrue(revive.recipeEnabled());
        assertEquals("TOTEM_OF_UNDYING", revive.material());
        assertEquals(10, revive.xpCost());
        assertEquals("DIAMOND", revive.ingredients().get('A'));

        reader = new ConfigReader(source(
                "revive.item.enabled", true,
                "revive.item.recipe.enabled", true,
                "revive.item.recipe.shape", List.of("AX")));
        assertFalse(PaperSettings.read(reader).revive().recipeEnabled());
        assertEquals(1, reader.problems().size(), reader.problems().toString());
    }

    @Test
    void displaysAreOffByDefaultAndValidateColoursAndStyles() {
        DisplaySettings defaults = PaperSettings.read(new ConfigReader(source())).displays();
        assertFalse(defaults.anyEnabled());
        assertEquals(20, defaults.updateTicks());
        assertEquals(new DisplaySettings.Bar(true, "RED", "SEGMENTED_10"), defaults.combat());

        ConfigReader reader = new ConfigReader(source(
                "displays.boss-bar.enabled", true,
                "displays.boss-bar.grace.color", "purple",
                "displays.boss-bar.grace.style", "notched_6",
                "displays.boss-bar.combat.color", "orange",
                "displays.boss-bar.spectator.enabled", false));
        DisplaySettings displays = PaperSettings.read(reader).displays();
        assertTrue(displays.bossBar());
        assertEquals(new DisplaySettings.Bar(true, "PURPLE", "SEGMENTED_6"), displays.grace());
        assertEquals("RED", displays.combat().color());
        assertFalse(displays.spectator().enabled());
        assertEquals(1, reader.problems().size(), reader.problems().toString());
    }

    @Test
    void effectsAreOffByDefault() {
        assertEquals(new EffectsSettings(false, false, false), PaperSettings.read(new ConfigReader(source())).effects());
        ConfigReader reader = new ConfigReader(source("effects.lightning.on-ban", true,
                "effects.lives-prefix.player-list", "yes"));
        assertEquals(new EffectsSettings(true, false, true), PaperSettings.read(reader).effects());
    }
}
