package sh.pcx.hardcoreban.bukkit.placeholder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;

/**
 * The %hardcoreban_...% values. PlaceholderAPI itself is not running here: the expansion is
 * called directly, as PlaceholderAPI would.
 */
class PlaceholdersTest extends PluginTestSupport {

    private String get(PlayerMock player, String params) {
        return plugin.placeholders().resolve(player.getUniqueId(), player.getName(), player, params);
    }

    private void livesOn() throws IOException {
        restartWithConfig(config -> config.replace("lives:\n  enabled: false", "lives:\n  enabled: true"));
        awaitLoaded();
    }

    @Test
    void livesStatusAndCounters() throws IOException {
        livesOn();
        PlayerMock alice = join("Alice");

        assertEquals("3", get(alice, "lives"));
        assertEquals("3", get(alice, "max_lives"));
        assertEquals("alive", get(alice, "status"));
        assertEquals("", get(alice, "time_remaining"));
        assertEquals("0", get(alice, "time_remaining_seconds"));
        assertEquals("0", get(alice, "deaths"));

        alice.setHealth(0);
        server.getScheduler().performOneTick();

        assertEquals("2", get(alice, "lives"));
        assertEquals("1", get(alice, "deaths"));
        assertEquals("0", get(alice, "bans"));
        assertEquals("unknown", get(alice, "last_cause"));
        assertTrue(get(alice, "lives_prefix").contains("2❤"), get(alice, "lives_prefix"));
        assertTrue(get(alice, "lives_prefix").contains("§"), "with colour codes");
    }

    @Test
    void aBannedPlayer() {
        PlayerMock alice = join("Alice");
        console("hcb ban Alice 2h");

        assertEquals("banned", get(alice, "status"));
        assertEquals("2h", get(alice, "time_remaining"));
        assertTrue(Long.parseLong(get(alice, "time_remaining_seconds")) > 7190);
        assertEquals("-", get(alice, "lives"), "lives are off");
        assertEquals("", get(alice, "current_life"));
        assertEquals("", get(alice, "lives_prefix"));
    }

    @Test
    void topListsAndOfflinePlayers() {
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        server.getScheduler().performTicks(60);
        alice.disconnect();
        awaitSaved();

        assertEquals("Alice", plugin.placeholders().resolve(null, null, null, "top_deaths_1_name"));
        assertEquals("1", plugin.placeholders().resolve(null, null, null, "top_deaths_1_value"));
        assertEquals("", plugin.placeholders().resolve(null, null, null, "top_deaths_2_name"));
        assertNull(plugin.placeholders().resolve(null, null, null, "top_kills_1_name"));
        assertNull(plugin.placeholders().resolve(null, null, null, "top_deaths_x_name"));
        assertNull(plugin.placeholders().resolve(null, null, null, "deaths"), "no player");
        assertEquals("banned", plugin.placeholders().resolve(alice.getUniqueId(), "Alice", null, "status"));
        assertEquals("alive", plugin.placeholders().resolve(UUID.randomUUID(), "Nobody", null, "status"));
    }

    @Test
    void unknownPlaceholdersAreNull() {
        PlayerMock alice = join("Alice");
        assertNull(get(alice, "frobnicate"));
    }

    @Test
    void theExpansionAnswersLikePlaceholderApiWouldAsk() {
        PlayerMock alice = join("Alice");
        HardcoreBanExpansion expansion = new HardcoreBanExpansion(plugin, plugin.placeholders());

        assertEquals("hardcoreban", expansion.getIdentifier());
        assertEquals(plugin.getDescription().getVersion(), expansion.getVersion());
        assertTrue(expansion.persist());
        assertEquals("alive", expansion.onRequest(alice, "status"));
        assertEquals("", expansion.onRequest(null, "top_bans_1_name"));
    }
}
