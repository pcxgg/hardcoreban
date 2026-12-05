package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.permissions.PermissionDefault;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreBanEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreUnbanEvent;
import sh.pcx.hardcoreban.bukkit.platform.PlatformType;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;

class EnforcementTest extends PluginTestSupport {

    @Test
    void startsOnThePaperPlatformWithSqlite() {
        assertTrue(plugin.isEnabled());
        assertEquals(PlatformType.PAPER, plugin.platform().type());
        assertTrue(Files.exists(plugin.getDataFolder().toPath().resolve("config.yml")));
        assertTrue(Files.exists(plugin.getDataFolder().toPath().resolve("messages.yml")));
        assertTrue(Files.exists(plugin.getDataFolder().toPath().resolve("bans.db")));
    }

    @Test
    void deathInAHardcoreWorldBansSpectatesAndKicksOnALaterTick() {
        PlayerMock alice = join("Alice");
        alice.setHealth(0);

        Ban ban = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(BanSource.DEATH, ban.source());
        assertEquals(24 * 3_600_000L, ban.durationMillis());
        assertNotNull(ban.death());
        assertEquals("world", ban.death().world());
        assertEquals(GameMode.SPECTATOR, alice.getGameMode());
        assertTrue(alice.isOnline(), "not kicked inside the death event");
        assertTrue(lines(alice).contains("You died in hardcore mode! You are banned for 1d."));
        server.getPluginManager().assertEventFired("death ban event", PlayerHardcoreBanEvent.class,
                event -> event.getPlayer() == alice && event.getSource() == BanSource.DEATH);
        PlayerStats stats = plugin.service().stats(alice.getUniqueId()).orElseThrow();
        assertTrue(stats.pluginSpectator());
        assertEquals(1, stats.deaths());

        server.getScheduler().performTicks(59);
        assertTrue(alice.isOnline(), "kick-delay-ticks is 60");
        server.getScheduler().performTicks(1);
        assertFalse(alice.isOnline());
    }

    @Test
    void aBannedPlayerIsRefusedAtPreLogin() {
        PlayerMock alice = join("Alice");
        adminBan(alice, 3_600_000);
        alice.disconnect();

        alice.reconnect();

        assertFalse(alice.isOnline(), "refused before joining");
    }

    @Test
    void deathsInTheNetherOfAHardcoreWorldAreBanned() {
        PlayerMock alice = join("Alice");
        alice.teleport(new Location(nether, 0, 64, 0));
        alice.setHealth(0);
        assertTrue(banned(alice.getUniqueId()));
    }

    @Test
    void deathsInOtherWorldsAreNotBanned() {
        PlayerMock alice = join("Alice");
        alice.teleport(new Location(lobby, 0, 64, 0));
        alice.setHealth(0);
        assertFalse(banned(alice.getUniqueId()));
        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
    }

    @Test
    void theBypassPermissionPreventsTheBan() {
        PlayerMock alice = join("Alice");
        alice.addAttachment(plugin, Enforcement.BYPASS_PERMISSION, true);
        alice.setHealth(0);
        assertFalse(banned(alice.getUniqueId()));
    }

    @Test
    void operatorsDoNotBypassByDefault() {
        assertEquals(PermissionDefault.FALSE,
                server.getPluginManager().getPermission(Enforcement.BYPASS_PERMISSION).getDefault());
        PlayerMock op = join("Op");
        op.setOp(true);
        op.setHealth(0);
        assertTrue(banned(op.getUniqueId()));
    }

    @Test
    void aCancelledBanEventPreventsTheBan() {
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void cancel(PlayerHardcoreBanEvent event) {
                event.setCancelled(true);
            }
        }, plugin);
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        assertFalse(banned(alice.getUniqueId()));
        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
    }

    @Test
    void withoutSpectatorTheKickFollowsOnTheNextTick() throws Exception {
        restartWithConfig(config -> config.replace("set-spectator: true", "set-spectator: false"));
        awaitLoaded();
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
        assertTrue(alice.isOnline());
        server.getScheduler().performOneTick();
        assertFalse(alice.isOnline());
    }

    @Test
    void staffInSpectatorAreNeverReset() {
        PlayerMock staff = join("Staff");
        staff.setGameMode(GameMode.SPECTATOR);
        staff.disconnect();
        staff.reconnect();
        server.getScheduler().performTicks(2);
        assertEquals(GameMode.SPECTATOR, staff.getGameMode());
    }

    @Test
    void aPlayerThePluginPutInSpectatorIsRestoredWhenTheyReturn() {
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        server.getScheduler().performTicks(60);
        assertFalse(alice.isOnline());
        alice.setHealth(20);
        lines(alice);

        plugin.enforcement().pardon(alice.getUniqueId(), "test", null);
        // MockBukkit's kick leaves the mock's own online flag set; disconnect clears it.
        alice.disconnect();
        alice.reconnect();

        assertTrue(alice.isOnline());
        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
        assertFalse(plugin.service().stats(alice.getUniqueId()).orElseThrow().pluginSpectator());
        assertTrue(lines(alice).contains("Your hardcore ban has expired. Your gamemode has been set to survival."));
    }

    @Test
    void anOnlinePlayerIsRestoredWhenTheBanExpires() {
        PlayerMock alice = join("Alice");
        awaitSaved();
        plugin.service().updateStats(alice.getUniqueId(), alice.getName(), s -> s.withPluginSpectator(true));
        alice.setGameMode(GameMode.SPECTATOR);
        adminBan(alice, 300);

        await("the expiry to restore Alice", () -> alice.getGameMode() == GameMode.SURVIVAL);

        server.getPluginManager().assertEventFired("expiry event", PlayerHardcoreUnbanEvent.class,
                event -> event.getPlayerId().equals(alice.getUniqueId()) && event.getType() == LiftType.EXPIRED
                        && !event.isRemote());
        assertFalse(banned(alice.getUniqueId()));
    }

    @Test
    void pardonFiresTheUnbanEventAndLetsThePlayerBackIn() {
        PlayerMock alice = join("Alice");
        adminBan(alice, 3_600_000);
        alice.disconnect();

        assertTrue(plugin.enforcement().pardon(alice.getUniqueId(), "Admin", "mistake").isPresent());

        server.getPluginManager().assertEventFired("pardon event", PlayerHardcoreUnbanEvent.class,
                event -> event.getType() == LiftType.PARDONED && "Admin".equals(event.getLiftedBy())
                        && "mistake".equals(event.getReason()));
        alice.reconnect();
        assertTrue(alice.isOnline());
    }

    @Test
    void bansSurviveARestart() {
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        awaitSaved();
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        awaitLoaded();

        assertTrue(banned(alice.getUniqueId()));
        assertTrue(plugin.service().stats(alice.getUniqueId()).orElseThrow().pluginSpectator());
    }

    @Test
    void failClosedRefusesLoginsWhileTheDatabaseIsUnreachable() throws Exception {
        restartWithConfig(config -> config
                .replace("type: \"sqlite\"", "type: \"mysql\"")
                .replace("port: 3306", "port: 1")
                .replace("host: \"localhost\"", "host: \"127.0.0.1\"")
                .replace("connection-timeout-ms: 5000", "connection-timeout-ms: 250"));

        PlayerMock alice = server.addPlayer("Alice");

        assertFalse(alice.isOnline());
        assertFalse(plugin.service().status().loaded());
    }

    @Test
    void failOpenLetsPlayersInWhileTheDatabaseIsUnreachable() throws Exception {
        restartWithConfig(config -> config
                .replace("fail-closed: true", "fail-closed: false")
                .replace("type: \"sqlite\"", "type: \"mysql\"")
                .replace("port: 3306", "port: 1")
                .replace("host: \"localhost\"", "host: \"127.0.0.1\"")
                .replace("connection-timeout-ms: 5000", "connection-timeout-ms: 250"));

        PlayerMock alice = server.addPlayer("Alice");

        assertTrue(alice.isOnline());
    }

    @Test
    void aBanDiscoveredFromAnotherServerKicksAnOnlinePlayer() {
        PlayerMock alice = join("Alice");
        // BanService reports a ban another server wrote (found on refresh) through this
        // callback, from the storage thread.
        Ban remote = Ban.simple(alice.getUniqueId(), "Alice", plugin.service().now(),
                plugin.service().now() + 3_600_000, BanSource.ADMIN, null, "other");
        plugin.service().ban(remote);
        Thread storage = new Thread(() -> plugin.enforcement().banDiscovered(remote));
        storage.start();
        await("Alice to be kicked", () -> !alice.isOnline());
    }
}
