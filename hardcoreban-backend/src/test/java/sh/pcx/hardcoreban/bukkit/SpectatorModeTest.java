package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreUnbanEvent;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.service.BanService;

/** spectator-mode: death bans served online as a spectator. */
class SpectatorModeTest extends PluginTestSupport {

    private void spectatorMode(String restoreAt) throws IOException {
        restartWithConfig(config -> config
                .replace("spectator-mode:\n  enabled: false", "spectator-mode:\n  enabled: true")
                .replace("restore-at: \"death\"", "restore-at: \"" + restoreAt + "\"")
                .replace("location: \"world 0 100 0\"", "location: \"lobby 5 70 -5\""));
        awaitLoaded();
    }

    private PlayerMock joined(String name) {
        PlayerMock player = join(name);
        await(name + "'s record", () -> plugin.service().stats(player.getUniqueId()).isPresent());
        return player;
    }

    /** A spectator-mode ban as a death would leave it, ending in {@code millis}. */
    private void spectatorBan(PlayerMock player, long millis) {
        long now = plugin.service().now();
        plugin.service().updateStats(player.getUniqueId(), player.getName(), s -> s.withPluginSpectator(true));
        player.setGameMode(GameMode.SPECTATOR);
        plugin.service().ban(new Ban(player.getUniqueId(), player.getName(), now, now + millis, BanSource.DEATH,
                BanMode.SPECTATOR, 0, null, "death", null));
    }

    @Test
    void aDeathKeepsThePlayerOnlineAsASpectator() throws IOException {
        spectatorMode("death");
        PlayerMock alice = joined("Alice");

        alice.setHealth(0);

        Ban ban = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(BanMode.SPECTATOR, ban.mode());
        assertEquals(GameMode.SPECTATOR, alice.getGameMode());
        assertTrue(lines(alice).contains("You died in hardcore mode! You are a spectator for 1d."));
        server.getScheduler().performTicks(100);
        assertTrue(alice.isOnline(), "never kicked");
        assertEquals(BanService.Access.ALLOWED, plugin.service().check(alice.getUniqueId()).access(),
                "logins are not refused");
        assertTrue(plugin.service().stats(alice.getUniqueId()).orElseThrow().pluginSpectator());
    }

    @Test
    void theSpectatorTimeSurvivesARelogAndARespawn() throws IOException {
        spectatorMode("death");
        PlayerMock alice = joined("Alice");
        alice.setHealth(0);
        alice.respawn();
        alice.setGameMode(GameMode.SURVIVAL);
        server.getScheduler().performTicks(2);
        assertEquals(GameMode.SPECTATOR, alice.getGameMode(), "a respawn does not end it");

        alice.disconnect();
        alice.setGameMode(GameMode.SURVIVAL);
        lines(alice);
        alice.reconnect();

        assertTrue(alice.isOnline());
        assertEquals(GameMode.SPECTATOR, alice.getGameMode());
        assertTrue(lines(alice).stream().anyMatch(line -> line.startsWith("You are a hardcore spectator for another")));
    }

    @Test
    void theEndOfTheTimeRestoresThePlayerAtTheConfiguredPlace() throws IOException {
        spectatorMode("location");
        PlayerMock alice = joined("Alice");
        awaitSaved();
        spectatorBan(alice, 300);

        await("the expiry to restore Alice", () -> alice.getGameMode() == GameMode.SURVIVAL);

        Location at = alice.getLocation();
        assertEquals("lobby", at.getWorld().getName());
        assertEquals(5, at.getX(), 0.001);
        assertEquals(70, at.getY(), 0.001);
        assertEquals(-5, at.getZ(), 0.001);
        await("the flag to clear", () -> !plugin.service().stats(alice.getUniqueId()).orElseThrow().pluginSpectator());
    }

    @Test
    void restoreAtSpawnUsesTheFirstHardcoreWorld() throws IOException {
        spectatorMode("spawn");
        PlayerMock alice = joined("Alice");
        alice.teleport(new Location(lobby, 300, 80, 300));
        awaitSaved();
        spectatorBan(alice, 60_000);

        plugin.enforcement().pardon(alice.getUniqueId(), "test", null);
        await("the pardon to restore Alice", () -> alice.getGameMode() == GameMode.SURVIVAL);

        assertEquals(world.getSpawnLocation(), alice.getLocation());
    }

    @Test
    void restoreAtDeathUsesTheSpawnWhenTheDeathWorldIsNotLoaded() throws IOException {
        spectatorMode("death");
        PlayerMock alice = joined("Alice");
        awaitSaved();
        spectatorBan(alice, 60_000);
        // A world that is not (or no longer) loaded, as after a hardcore world was reset.
        alice.setLastDeathLocation(new Location(new org.mockbukkit.mockbukkit.world.WorldMock(), 7, 64, 7));

        plugin.enforcement().pardon(alice.getUniqueId(), "test", null);
        await("the pardon to restore Alice", () -> alice.getGameMode() == GameMode.SURVIVAL);

        assertEquals(world.getSpawnLocation(), alice.getLocation());
    }

    @Test
    void restoreAtStayLeavesThePlayerWhereTheyAre() throws IOException {
        spectatorMode("stay");
        PlayerMock alice = joined("Alice");
        Location flown = new Location(world, 40, 90, 40);
        alice.teleport(flown);
        awaitSaved();
        spectatorBan(alice, 60_000);

        plugin.enforcement().pardon(alice.getUniqueId(), "test", null);
        await("the pardon to restore Alice", () -> alice.getGameMode() == GameMode.SURVIVAL);

        assertEquals(flown, alice.getLocation());
    }

    @Test
    void adminBansStillKeepThePlayerOut() throws IOException {
        spectatorMode("death");
        PlayerMock alice = joined("Alice");

        console("hcb ban Alice 1h");
        server.getScheduler().performTicks(2);

        assertEquals(BanMode.BAN, plugin.service().activeBan(alice.getUniqueId()).orElseThrow().mode());
        assertFalse(alice.isOnline());
    }

    @Test
    void checkAndListShowSpectators() throws IOException {
        spectatorMode("death");
        PlayerMock alice = joined("Alice");
        alice.setHealth(0);
        consoleLines();

        console("hcb check Alice");
        List<String> check = consoleLines();
        assertEquals(1, check.size());
        assertTrue(check.get(0).startsWith("Alice is banned for") && check.get(0).contains("(death, spectator"),
                check.toString());

        console("hcb list");
        List<String> list = consoleLines();
        assertTrue(list.stream().anyMatch(line -> line.contains("Alice") && line.contains("(death, spectator)")),
                list.toString());
    }

    /**
     * A pardon that lands after the time ran out but before the expiry sweep must not swallow the
     * expiry: the player is restored and the unban event fires exactly once, as an expiry.
     */
    @Test
    void aPardonInTheExpiryGapStillRestoresThePlayerOnce() throws Exception {
        spectatorMode("stay");
        PlayerMock alice = joined("Alice");
        awaitSaved();
        List<LiftType> unbans = new ArrayList<>();
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onUnban(PlayerHardcoreUnbanEvent event) {
                unbans.add(event.getType());
            }
        }, plugin);
        spectatorBan(alice, 1);
        Thread.sleep(5);

        assertTrue(plugin.enforcement().pardon(alice.getUniqueId(), "test", null).isEmpty(),
                "an expired ban is not pardoned");
        await("the expiry to restore Alice", () -> alice.getGameMode() == GameMode.SURVIVAL);
        server.getScheduler().performTicks(40);

        assertEquals(List.of(LiftType.EXPIRED), unbans);
    }
}
