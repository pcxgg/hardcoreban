package sh.pcx.hardcoreban.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static sh.pcx.hardcoreban.common.config.SettingsTest.source;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LegacyConfigTest {

    /** The 1.1.1 Paper config.yml as shipped, with a 30-day ban (which 1.1.x overflowed). */
    private static MapConfigSource legacyPaper() {
        return source(
                "ban-duration.unit", "hours",
                "ban-duration.amount", 720,
                "hardcore-world", "hcworld",
                "affect-all-worlds", false,
                "reset-gamemode", "SURVIVAL",
                "set-spectator-on-death", true,
                "kick-delay-ticks", 100,
                "check-interval", 60,
                "database.host", "db.local",
                "database.port", 3307,
                "database.database", "mc",
                "database.username", "hc",
                "database.password", "secret",
                "log-level", "FINE",
                "messages.death-ban", "<red>Dead for {time}",
                "messages.kick-message", "<red>Bye {time}");
    }

    @Test
    void detectsLegacyFiles() {
        assertTrue(LegacyConfig.isLegacy(legacyPaper()));
        assertTrue(LegacyConfig.isLegacy(source("hardcore-server", "hc")));
        assertFalse(LegacyConfig.isLegacy(source("config-version", 2, "hardcore-world", "x")));
        assertFalse(LegacyConfig.isLegacy(source()));
    }

    @Test
    void migratesPaperConfig() {
        List<String> notes = new ArrayList<>();
        Map<String, Object> out = LegacyConfig.migratePaper(legacyPaper(), notes);
        assertEquals("30d", out.get("ban-duration"));
        assertEquals(List.of("hcworld"), out.get("worlds.hardcore-worlds"));
        assertEquals(false, out.get("worlds.affect-all-worlds"));
        assertEquals(true, out.get("death.set-spectator"));
        assertEquals(100, out.get("death.kick-delay-ticks"));
        assertEquals("mysql", out.get("storage.type"));
        assertEquals("db.local", out.get("storage.mysql.host"));
        assertEquals(3307, out.get("storage.mysql.port"));
        assertEquals("mc", out.get("storage.mysql.database"));
        assertEquals("hc", out.get("storage.mysql.username"));
        assertEquals("secret", out.get("storage.mysql.password"));
        assertEquals(false, out.get("storage.mysql.ssl"));
        assertEquals(true, out.get("debug"));
        assertTrue(notes.stream().anyMatch(n -> n.contains("include-dimensions")));
        assertTrue(notes.stream().anyMatch(n -> n.contains("check-interval")));

        // The migrated values read back cleanly as 2.0 settings.
        ConfigReader reader = new ConfigReader(source(out.entrySet().stream()
                .flatMap(e -> java.util.stream.Stream.of(e.getKey(), e.getValue())).toArray()));
        PaperSettings settings = PaperSettings.read(reader);
        assertEquals(Duration.ofDays(30).toMillis(), settings.banDuration().toMillis());
        assertTrue(settings.worlds().matches("hcworld_nether"));
        assertEquals(StorageType.MYSQL, settings.storage().type());
        assertEquals(List.of(), reader.problems());
    }

    @Test
    void paperMessagesAreCarriedOver() {
        assertEquals(Map.of("death-ban", "<red>Dead for {time}", "kick-message", "<red>Bye {time}"),
                LegacyConfig.paperMessages(legacyPaper()));
    }

    @Test
    void badLegacyDurationKeepsDefault() {
        List<String> notes = new ArrayList<>();
        Map<String, Object> out = LegacyConfig.migratePaper(
                source("ban-duration.unit", "minutes", "ban-duration.amount", "lots"), notes);
        assertFalse(out.containsKey("ban-duration"));
        assertTrue(notes.get(0).startsWith("ban-duration"));
    }

    @Test
    void migratesVelocityConfig() {
        List<String> notes = new ArrayList<>();
        Map<String, Object> out = LegacyConfig.migrateProxy(source(
                "hardcore-server", "hc",
                "check-interval", 15,
                "database.host", "db",
                "messages.title-banned", "<red>Nope"), notes);
        assertEquals(List.of("hc"), out.get("hardcore-servers"));
        assertEquals("mysql", out.get("storage.type"));
        assertEquals("db", out.get("storage.mysql.host"));
        assertEquals(15, out.get("storage.refresh-interval-seconds"));
        assertEquals("<red>Nope", out.get("messages.title-banned"));
        assertEquals(1, notes.size());
    }
}
