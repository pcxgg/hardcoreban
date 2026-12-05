package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.config.ConfigFiles;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.time.BanDuration;

/** A config.yml that is not valid YAML must not switch enforcement off. */
class BrokenConfigTest extends PluginTestSupport {

    private Path file(String name) {
        return plugin.getDataFolder().toPath().resolve(name);
    }

    private void restartWithBrokenConfig() throws Exception {
        server.getPluginManager().disablePlugin(plugin);
        Files.writeString(file("config.yml"), "ban-duration: [\n  oops: \"\n", StandardCharsets.UTF_8);
        server.getPluginManager().enablePlugin(plugin);
    }

    @Test
    void aBrokenConfigFallsBackToTheLastOneThatLoaded() throws Exception {
        restartWithConfig(config -> config.replace("ban-duration: \"24h\"", "ban-duration: \"3d\""));
        awaitLoaded();
        assertTrue(Files.isRegularFile(file(ConfigFiles.LAST_GOOD)));
        PlayerMock alice = join("Alice");
        adminBan(alice, 3_600_000);
        awaitSaved();
        alice.disconnect();

        restartWithBrokenConfig();

        assertTrue(plugin.isEnabled(), "the plugin keeps running");
        assertEquals(BanDuration.of(Duration.ofDays(3)), plugin.settings().banDuration());
        awaitLoaded();
        alice.reconnect();
        assertFalse(alice.isOnline(), "bans are still enforced");
        PlayerMock bob = join("Bob");
        bob.setHealth(0);
        assertTrue(banned(bob.getUniqueId()), "deaths still ban");
    }

    @Test
    void withoutAnEarlierConfigEveryLoginIsRefused() throws Exception {
        PlayerMock alice = join("Alice");
        alice.disconnect();
        Files.delete(file(ConfigFiles.LAST_GOOD));

        restartWithBrokenConfig();

        assertTrue(plugin.isEnabled(), "the plugin keeps running");
        assertTrue(plugin.settings().failClosed());
        server.getScheduler().performTicks(40);
        assertEquals(BanService.Access.UNAVAILABLE, plugin.service().check(alice.getUniqueId()).access());
        assertFalse(plugin.service().status().connected(), "no database is opened on stand-in settings");
        alice.reconnect();
        assertFalse(alice.isOnline(), "refused while the ban list is unknown");
    }

    @Test
    void aBrokenMessagesFileOnlyCostsItsCustomisations() throws Exception {
        Files.writeString(file("messages.yml"), "death-ban: [\n", StandardCharsets.UTF_8);
        consoleLines();

        console("hcb reload");

        assertEquals("HardcoreBan reloaded.", consoleLines().get(0));
        assertTrue(plugin.messages().get("death-ban").contains("You died in hardcore mode"));
    }
}
