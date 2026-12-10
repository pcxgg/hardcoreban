package sh.pcx.hardcoreban.bukkit.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreBanEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreUnbanEvent;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.storage.SqlBanStorage;
import sh.pcx.hardcoreban.common.time.BanDuration;

class HardcoreBanCommandTest extends PluginTestSupport {

    @Test
    void banKicksAnOnlinePlayerAndFiresTheEvent() {
        PlayerMock alice = join("Alice");

        console("hcb ban Alice 2h griefing the spawn");

        Ban ban = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(BanSource.ADMIN, ban.source());
        assertEquals(2 * 3_600_000L, ban.durationMillis());
        assertEquals("griefing the spawn", ban.reason());
        assertEquals("CONSOLE", ban.bannedBy());
        assertTrue(consoleLines().contains("Banned Alice from hardcore mode for 2h."));
        server.getPluginManager().assertEventFired("admin ban event", PlayerHardcoreBanEvent.class,
                event -> event.getSource() == BanSource.ADMIN && event.getPlayer() == alice);
        assertTrue(alice.isOnline(), "kicked on the next tick, not inside the command");
        server.getScheduler().performOneTick();
        assertFalse(alice.isOnline());
    }

    @Test
    void banAcceptsLongDurationsWithoutOverflow() {
        PlayerMock alice = join("Alice");
        console("hcb ban Alice 30d");
        assertEquals(Duration.ofDays(30).toMillis(),
                plugin.service().activeBan(alice.getUniqueId()).orElseThrow().durationMillis());
    }

    @Test
    void banPermanent() {
        PlayerMock alice = join("Alice");
        console("hcb ban Alice permanent");
        assertTrue(plugin.service().activeBan(alice.getUniqueId()).orElseThrow().isPermanent());
        assertTrue(consoleLines().contains("Banned Alice from hardcore mode for permanent."));
    }

    @Test
    void banRejectsABadDuration() {
        join("Alice");
        console("hcb ban Alice soon");
        List<String> lines = consoleLines();
        assertTrue(lines.get(0).startsWith("Invalid duration: 'soon'"), lines.toString());
    }

    @Test
    void banFindsAnOfflinePlayerByTheNameTheDatabaseKnows() {
        PlayerMock bob = join("Bob");
        awaitSaved();
        bob.disconnect();

        console("hcb ban bob 1d");

        assertTrue(plugin.service().activeBan(bob.getUniqueId()).isPresent(), "case-insensitive, offline");
    }

    @Test
    void banOfANameNobodyKnowsIsRefused() {
        console("hcb ban Nobody 1d");
        awaitConsole("No player named Nobody is online or has played while HardcoreBan was installed.");
    }

    @Test
    void unbanAndItsAliasesLiftTheBan() {
        PlayerMock alice = join("Alice");
        for (String alias : List.of("unban", "pardon", "reset")) {
            adminBan(alice, 3_600_000);
            consoleLines();
            console("hcb " + alias + " Alice sorry");
            assertFalse(plugin.service().activeBan(alice.getUniqueId()).isPresent(), alias);
            assertTrue(consoleLines().contains("Lifted the hardcore ban of Alice."), alias);
        }
        server.getPluginManager().assertEventFired("pardon event", PlayerHardcoreUnbanEvent.class,
                event -> event.getType() == LiftType.PARDONED && "sorry".equals(event.getReason()));
    }

    @Test
    void unbanOfAPlayerWhoIsNotBanned() {
        join("Alice");
        console("hcb unban Alice");
        // Answered after the ban list has been read again (see the next test).
        awaitConsole("is not banned");
        assertEquals(List.of("Alice is not banned."), consoleLines());
    }

    /**
     * Two servers on one database: a ban made on the other server since this one last read the
     * ban list is lifted, not answered with "not banned" (the proxy trial found this: an unban on
     * the second hardcore server seconds after a ban on the first did nothing).
     */
    @Test
    void unbanLiftsABanAnotherServerMadeSinceTheLastRefresh() throws Exception {
        PlayerMock alice = join("Alice");
        awaitSaved();
        alice.disconnect();
        long now = plugin.service().now();
        SqlBanStorage otherServer = new SqlBanStorage(plugin.settings().storage(), plugin.getDataFolder().toPath(),
                false, line -> { });
        try {
            otherServer.init();
            otherServer.insertBan(Ban.simple(alice.getUniqueId(), "Alice", now, now + 3_600_000, BanSource.ADMIN,
                    "elsewhere", "Admin"));
        } finally {
            otherServer.close();
        }
        assertFalse(banned(alice.getUniqueId()), "this server has not read the ban yet");

        console("hcb unban Alice");

        awaitConsole("Lifted the hardcore ban of Alice.");
        assertFalse(banned(alice.getUniqueId()));
        awaitSaved();
        SqlBanStorage check = new SqlBanStorage(plugin.settings().storage(), plugin.getDataFolder().toPath(),
                false, line -> { });
        try {
            check.init();
            assertTrue(check.loadActiveBans().stream().noneMatch(ban -> ban.uuid().equals(alice.getUniqueId())),
                    "lifted in the database too");
        } finally {
            check.close();
        }
    }

    @Test
    void checkShowsTimeLeftAndReason() {
        join("Alice");
        console("hcb ban Alice 1d broke the rules");
        consoleLines();

        console("hcb check Alice");

        String line = consoleLines().get(0);
        assertTrue(line.startsWith("Alice is banned for 1d more (admin, by CONSOLE)"), line);
        assertTrue(line.endsWith("Reason: broke the rules"), line);
    }

    @Test
    void checkOfADeathBanLeavesOutTheIssuerAndReason() {
        PlayerMock steve = join("Steve");
        steve.disconnect();
        long now = plugin.service().now();
        plugin.service().ban(Ban.simple(steve.getUniqueId(), "Steve", now,
                now + 24 * 3_600_000L, BanSource.DEATH, null, "death"));

        console("hcb check Steve");

        assertEquals(List.of("Steve is banned for 1d more (death)"), consoleLines());
    }

    @Test
    void checkOfAPlayerWhoIsNotBanned() {
        join("Alice");
        console("hcb check Alice");
        assertEquals(List.of("Alice is not banned."), consoleLines());
    }

    @Test
    void listIsPaginated() {
        for (int i = 0; i < 12; i++) {
            adminBan(join("P" + i), 3_600_000L * (i + 1));
        }
        console("hcb list");
        List<String> page1 = consoleLines();
        assertEquals("Hardcore bans: 12 (page 1/2)", page1.get(0));
        assertEquals(11, page1.size());
        assertTrue(page1.get(1).startsWith(" - P0: 1h left"), page1.get(1));

        console("hcb list 2");
        List<String> page2 = consoleLines();
        assertEquals("Hardcore bans: 12 (page 2/2)", page2.get(0));
        assertEquals(3, page2.size());

        console("hcb list x");
        assertEquals(List.of("'x' is not a page number."), consoleLines());
    }

    @Test
    void listWhenNobodyIsBanned() {
        console("hcb list");
        assertEquals(List.of("Nobody is banned."), consoleLines());
    }

    @Test
    void historyIsReadFromTheDatabase() {
        join("Alice");
        console("hcb ban Alice 1h first");
        console("hcb unban Alice oops");
        // Bans are identified by player and creation time: keep the two apart.
        sleep(5);
        console("hcb ban Alice 2h second");
        awaitSaved();
        consoleLines();

        console("hcb history Alice");
        awaitConsole("Ban history");

        List<String> lines = consoleLines();
        assertEquals(3, lines.size(), lines.toString());
        assertEquals("Ban history of Alice, newest first:", lines.get(0));
        assertTrue(lines.get(1).contains("admin, 2h: active, 2h left"), lines.get(1));
        assertTrue(lines.get(2).contains("admin, 1h: pardoned by CONSOLE (oops)"), lines.get(2));
    }

    @Test
    void historyShowsTheCauseWorldAndPlaceOfADeath() {
        PlayerMock alice = join("Alice");
        alice.teleport(new org.bukkit.Location(world, 12.7, 64, -3.2));
        alice.setHealth(0);
        server.getScheduler().performTicks(60);
        awaitSaved();
        consoleLines();

        console("hcb history Alice");
        awaitConsole("Ban history");

        List<String> lines = consoleLines();
        assertEquals(3, lines.size(), lines.toString());
        assertTrue(lines.get(1).contains("death, 1d: active"), lines.get(1));
        assertEquals("died of unknown in world at 12 64 -4", lines.get(2).strip());
    }

    @Test
    void historyStatusTexts() {
        HardcoreBanCommand command = new HardcoreBanCommand(plugin);
        long now = 10_000_000;
        Ban ban = Ban.simple(java.util.UUID.randomUUID(), "A", now - 1000, now + 60_000, BanSource.DEATH, null, null);
        assertEquals("active, 1m left", command.status(new HistoryEntry(1, ban, null, null, null, null), now));
        assertEquals("expired", command.status(
                new HistoryEntry(1, ban, now, null, null, LiftType.EXPIRED), now));
        assertEquals("replaced by a newer ban", command.status(
                new HistoryEntry(1, ban, now, null, null, LiftType.REPLACED), now));
        assertEquals("revived by Bob", command.status(
                new HistoryEntry(1, ban, now, "Bob", null, LiftType.REVIVED), now));
        assertEquals("pardoned by Bob (oops)", command.status(
                new HistoryEntry(1, ban, now, "Bob", "oops", LiftType.PARDONED), now));
    }

    /** With language: de the help, history statuses, stats suffix and durations are German. */
    @Test
    void theCommandOutputFollowsTheLanguage() throws Exception {
        restartWithConfig(config -> config.replace("language: \"en\"", "language: \"de\""));
        awaitLoaded();
        join("Alice");
        console("hcb ban Alice 1d2h");
        awaitSaved();
        consoleLines();

        console("hcb help");
        List<String> help = consoleLines();
        assertTrue(help.stream().anyMatch(l -> l.endsWith("- Einen Spieler im Hardcore-Modus bannen")), help.toString());

        console("hcb stats Alice");
        List<String> stats = consoleLines();
        assertTrue(stats.stream().anyMatch(l -> l.contains("gebannt, noch 1T 2Std")), stats.toString());

        console("hcb history Alice");
        awaitConsole("Alice");
        List<String> history = consoleLines();
        assertTrue(history.stream().anyMatch(l -> l.contains("1T 2Std: aktiv, noch 1T 2Std")), history.toString());

        HardcoreBanCommand command = new HardcoreBanCommand(plugin);
        long now = 10_000_000;
        Ban ban = Ban.simple(java.util.UUID.randomUUID(), "A", now - 1000, now + 60_000, BanSource.DEATH, null, null);
        assertEquals("aufgehoben von Bob (oops)", command.status(
                new HistoryEntry(1, ban, now, "Bob", "oops", LiftType.PARDONED), now));
    }

    @Test
    void infoShowsPlatformAndStorage() {
        console("hcb info");
        List<String> lines = consoleLines();
        assertEquals("HardcoreBan 2.1.1 on Paper", lines.get(0));
        assertTrue(lines.get(1).startsWith("Storage: SQLite (bans.db) (connected"), lines.get(1));
    }

    @Test
    void reloadAppliesNewSettingsAndFlagsStorageChanges() throws Exception {
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, Files.readString(config)
                .replace("ban-duration: \"24h\"", "ban-duration: \"3d\"")
                .replace("type: \"sqlite\"", "type: \"mysql\""));

        console("hcb reload");

        assertEquals(BanDuration.of(Duration.ofDays(3)), plugin.settings().banDuration());
        assertEquals(List.of("HardcoreBan reloaded.",
                "The storage settings changed; they take effect after a server restart."), consoleLines());
    }

    @Test
    void reloadKeepsTheOldSettingsWhenTheFileIsBroken() throws Exception {
        Files.writeString(plugin.getDataFolder().toPath().resolve("config.yml"), "ban-duration: [\n");
        console("hcb reload");
        assertTrue(consoleLines().get(0).startsWith("Reload failed, the previous settings stay active"));
        assertEquals(BanDuration.of(Duration.ofHours(24)), plugin.settings().banDuration());
    }

    @Test
    void subcommandsNeedTheirPermission() {
        PlayerMock alice = join("Alice");
        PlayerMock bob = join("Bob");
        alice.performCommand("hcb ban Bob 1d");
        assertFalse(plugin.service().activeBan(bob.getUniqueId()).isPresent());
        assertEquals(List.of("You don't have permission to do that."), lines(alice));

        alice.addAttachment(plugin, "hardcoreban.check", true);
        alice.performCommand("hcb check");
        assertEquals(List.of("Alice is not banned."), lines(alice));
    }

    @Test
    void helpListsOnlyPermittedSubcommands() {
        PlayerMock alice = join("Alice");
        alice.addAttachment(plugin, "hardcoreban.list", true);
        alice.performCommand("hcb");
        assertEquals(List.of("HardcoreBan 2.1.1", "/hcb list [page] - List active hardcore bans",
                "/hcb stats [player] - Show hardcore statistics",
                "/hcb top <deaths|survival|bans> [page] - Show the top players"), lines(alice),
                "stats and top are for everyone");
    }

    @Test
    void unknownSubcommand() {
        console("hardcoreban frobnicate");
        assertEquals(List.of("Unknown subcommand. Use /hardcoreban help for a list."), consoleLines());
    }

    @Test
    void tabCompletionUsesOnlyTheCacheAndOnlinePlayers() {
        join("Alice");
        PlayerMock bob = join("Bob");
        adminBan(bob, 3_600_000);
        HardcoreBanCommand command = new HardcoreBanCommand(plugin);

        assertEquals(List.of("ban"), command.complete(server.getConsoleSender(), new String[] {"b"}));
        assertEquals(List.of("pardon"), command.complete(server.getConsoleSender(), new String[] {"p"}));
        assertEquals(List.of("Alice"), command.complete(server.getConsoleSender(), new String[] {"ban", "al"}));
        assertEquals(List.of("1h", "12h", "1d"), command.complete(server.getConsoleSender(),
                new String[] {"ban", "Alice", "1"}));
        assertEquals(List.of("Bob"), command.complete(server.getConsoleSender(), new String[] {"unban", ""}));
        assertEquals(List.of("1"), command.complete(server.getConsoleSender(), new String[] {"list", ""}));

        PlayerMock nobody = join("Nobody");
        assertEquals(List.of("help", "stats", "top"), command.complete(nobody, new String[] {""}));
        assertEquals(List.of(), command.complete(nobody, new String[] {"ban", ""}));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
