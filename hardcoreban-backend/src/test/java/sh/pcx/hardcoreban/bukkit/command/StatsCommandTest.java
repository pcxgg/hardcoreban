package sh.pcx.hardcoreban.bukkit.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;
import sh.pcx.hardcoreban.common.model.PlayerStats;

/** /hardcoreban stats and top, and the life-start bookkeeping they show. */
class StatsCommandTest extends PluginTestSupport {

    private UUID deadAlice() {
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        server.getScheduler().performTicks(60);
        alice.disconnect();
        awaitSaved();
        return alice.getUniqueId();
    }

    @Test
    void statsShowCountsStatusAndRecentDeaths() {
        deadAlice();
        consoleLines();

        console("hcb stats alice");

        List<String> lines = consoleLines();
        assertEquals("Hardcore statistics of Alice:", lines.get(0));
        assertTrue(lines.get(1).startsWith("Status: banned, "), lines.toString());
        assertTrue(lines.contains("Deaths: 1, bans: 1, ban level: 0"), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("Current life: -, longest life: ")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("Last death: ")), lines.toString());
        // The recent deaths come from the database: often later, but sometimes already among the
        // lines above, which consoleLines() has taken out of the buffer awaitConsole reads.
        if (lines.stream().noneMatch(l -> l.contains("Recent deaths, newest first:"))) {
            awaitConsole("Recent deaths, newest first:");
        }
    }

    @Test
    void statsOfSomebodyWithoutDataSaysSo() {
        PlayerMock bob = join("Bob");
        awaitSaved();
        console("hcb stats " + UUID.randomUUID());
        assertTrue(consoleLines().get(0).endsWith("has no hardcore statistics yet."));
        assertTrue(bob.isOnline());
    }

    @Test
    void playersSeeTheirOwnStatsButNeedAPermissionForOthers() {
        PlayerMock bob = join("Bob");
        join("Carol");
        awaitSaved();

        bob.performCommand("hcb stats");
        assertEquals("Hardcore statistics of Bob:", lines(bob).get(0));

        bob.performCommand("hcb stats Carol");
        assertEquals(List.of("You don't have permission to do that."), lines(bob));
    }

    @Test
    void topListsRankPlayers() {
        deadAlice();
        join("Bob");
        awaitSaved();
        consoleLines();

        console("hcb top deaths");
        assertEquals(List.of("Top deaths (page 1/1)", "1. Alice: 1"), consoleLines());

        console("hcb top survival");
        List<String> survival = consoleLines();
        assertEquals("Top longest lives (page 1/1)", survival.get(0));

        console("hcb top kills");
        assertTrue(consoleLines().get(0).startsWith("Usage: /hcb top"));

        console("hcb top bans 0");
        assertEquals(List.of("'0' is not a page number."), consoleLines());
    }

    @Test
    void topCompletesCategories() {
        PlayerMock bob = join("Bob");
        assertEquals(List.of("survival"), server.getCommandTabComplete(bob, "hcb top s"));
    }

    @Test
    void theFirstJoinStartsALifeAndAReturnAfterABanStartsTheNext() {
        PlayerMock alice = join("Alice");
        awaitSaved();
        PlayerStats joined = plugin.service().stats(alice.getUniqueId()).orElseThrow();
        assertTrue(joined.lifeStartedAt() > 0, "life starts at the first join");
        assertFalse(joined.returnPending());

        console("hcb ban Alice 1h");
        server.getScheduler().performOneTick();
        assertTrue(plugin.service().stats(alice.getUniqueId()).orElseThrow().returnPending());

        alice.disconnect();
        console("hcb unban Alice");
        alice.reconnect();
        PlayerStats back = plugin.service().stats(alice.getUniqueId()).orElseThrow();
        assertFalse(back.returnPending(), "cleared on the first return");
        assertTrue(back.lifeStartedAt() >= joined.lifeStartedAt());
    }

    @Test
    void statsAndTopCanBeSwitchedOffInTheConfig() throws java.io.IOException {
        deadAlice();
        restartWithConfig(config -> config.replace("stats:\n  enabled: true", "stats:\n  enabled: false"));
        consoleLines();

        console("hcb stats Alice");
        console("hcb top deaths");
        console("hcb help");

        List<String> lines = consoleLines();
        assertEquals("You don't have permission to do that.", lines.get(0));
        assertEquals("You don't have permission to do that.", lines.get(1));
        assertTrue(lines.stream().noneMatch(l -> l.contains("/hcb stats") || l.contains("/hcb top")), lines.toString());
    }
}
