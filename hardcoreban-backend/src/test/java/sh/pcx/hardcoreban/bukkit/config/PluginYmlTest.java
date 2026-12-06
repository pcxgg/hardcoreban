package sh.pcx.hardcoreban.bukkit.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** The bundled plugin.yml. */
class PluginYmlTest {

    @Test
    void linksToTheLowerCaseRepository() throws Exception {
        try (Reader reader = new InputStreamReader(Objects.requireNonNull(
                PluginYmlTest.class.getClassLoader().getResourceAsStream("plugin.yml")), StandardCharsets.UTF_8)) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(reader);
            assertEquals("https://github.com/pcxgg/hardcoreban", yaml.getString("website"));
        }
    }
}
