package sh.pcx.hardcoreban.bukkit.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.bukkit.testkit.DescriptorContract;

/**
 * The bundled plugin.yml: the test kit's {@link DescriptorContract} (main class, Folia, API
 * version, commands, permissions) and what is particular to HardcoreBan.
 */
class PluginYmlTest extends DescriptorContract {

    @Test
    void theNameIsThePluginName() {
        assertEquals("HardcoreBan", descriptor.getString("name"));
        assertEquals("hardcoreban", id);
    }

    @Test
    void linksToTheLowerCaseRepository() {
        assertEquals("https://github.com/pcxgg/hardcoreban", descriptor.getString("website"));
    }
}
