package sh.pcx.hardcoreban.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
