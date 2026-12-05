package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** The action-bar lives counter, the countdown boss bar and /hardcoreban display. */
class DisplaysTest extends PluginTestSupport {

    private static final String LIVES_ON = "lives:\n  enabled: true";
    private static final String ACTION_BAR_ON = "action-bar:\n    # Lives counter above the hotbar while in a hardcore "
            + "world (needs lives.enabled).\n    enabled: true";
    private static final String BOSS_BAR_ON = "  boss-bar:\n    # Boss bar counting down the time left as a "
            + "spectator, in combat or in the grace period.\n    enabled: true";

    private void configure(String... replacements) throws IOException {
        UnaryOperator<String> edit = config -> {
            String out = config;
            for (String on : replacements) {
                String off = on.replace("enabled: true", "enabled: false");
                if (on.startsWith("grace-period") || on.startsWith("restore-at")) {
                    continue;
                }
                assertTrue(out.contains(off), "config.yml contains " + off);
                out = out.replace(off, on);
            }
            for (String on : replacements) {
                if (on.startsWith("grace-period")) {
                    out = out.replace("grace-period: \"0\"", on);
                }
            }
            return out;
        };
        restartWithConfig(edit);
        awaitLoaded();
    }

    private PlayerMock joined(String name) {
        PlayerMock player = join(name);
        await(name + "'s record", () -> plugin.service().stats(player.getUniqueId()).isPresent());
        return player;
    }

    private static List<String> actionBars(PlayerMock player) {
        List<String> out = new ArrayList<>();
        Component bar;
        while ((bar = player.nextActionBar()) != null) {
            out.add(plain(bar));
        }
        return out;
    }

    private static BossBar onlyBossBar(PlayerMock player) {
        List<BossBar> bars = new ArrayList<>();
        player.activeBossBars().forEach(bars::add);
        assertEquals(1, bars.size(), "boss bars shown: " + bars);
        return bars.get(0);
    }

    private static boolean noBossBar(PlayerMock player) {
        return !player.activeBossBars().iterator().hasNext();
    }

    @Test
    void theActionBarCountsLivesInHardcoreWorlds() throws IOException {
        configure(LIVES_ON, ACTION_BAR_ON);
        PlayerMock alice = joined("Alice");
        server.getScheduler().performTicks(21);
        assertTrue(actionBars(alice).contains("❤ 3/3 lives"));

        alice.setHealth(0);
        alice.respawn();
        alice.setHealth(0);
        alice.respawn();
        server.getScheduler().performTicks(21);
        List<String> bars = actionBars(alice);
        assertEquals("❤ Last life!", bars.get(bars.size() - 1));

        alice.teleport(new Location(lobby, 0, 64, 0));
        server.getScheduler().performTicks(21);
        assertEquals(List.of(), actionBars(alice), "not outside hardcore worlds");
    }

    @Test
    void aPlayerCanSwitchTheActionBarOff() throws IOException {
        configure(LIVES_ON, ACTION_BAR_ON);
        PlayerMock alice = joined("Alice");
        lines(alice);

        alice.performCommand("hcb display actionbar off");

        assertEquals(List.of("Your action bar is now off."), lines(alice));
        assertEquals(Boolean.FALSE, plugin.service().stats(alice.getUniqueId()).orElseThrow().actionBar());
        actionBars(alice);
        server.getScheduler().performTicks(45);
        assertEquals(List.of(), actionBars(alice));

        alice.performCommand("hcb display actionbar on");
        server.getScheduler().performTicks(21);
        assertTrue(actionBars(alice).contains("❤ 3/3 lives"));
    }

    @Test
    void theDisplayCommandIsHiddenWhileDisplaysAreOff() {
        PlayerMock alice = joined("Alice");
        lines(alice);
        alice.performCommand("hcb display actionbar off");
        assertEquals(List.of("You don't have permission to do that."), lines(alice));
    }

    @Test
    void theBossBarCountsDownSpectatorTime() throws IOException {
        configure(BOSS_BAR_ON, "spectator-mode:\n  enabled: true");
        PlayerMock alice = joined("Alice");
        server.getScheduler().performTicks(2);
        assertTrue(noBossBar(alice));

        alice.setHealth(0);
        alice.respawn();
        server.getScheduler().performTicks(45);
        BossBar bar = onlyBossBar(alice);
        assertEquals("Spectating: 1d left", plain(bar.name()));
        assertEquals(BossBar.Color.WHITE, bar.color());
        assertEquals(BossBar.Overlay.PROGRESS, bar.overlay());
        assertTrue(bar.progress() > 0.99f);

        plugin.enforcement().pardon(alice.getUniqueId(), "test", null);
        server.getScheduler().performTicks(21);
        assertTrue(noBossBar(alice));
    }

    @Test
    void theBossBarShowsTheCombatTag() throws IOException {
        configure(BOSS_BAR_ON, "combat-log:\n  enabled: true");
        PlayerMock alice = joined("Alice");
        plugin.combat().tag(alice.getUniqueId(),
                new CombatTracker.Tag(plugin.combat().now() + 15_000, null, "ZOMBIE", "MOB"));

        server.getScheduler().performTicks(21);

        BossBar bar = onlyBossBar(alice);
        assertTrue(plain(bar.name()).startsWith("In combat: 1"), plain(bar.name()));
        assertEquals(BossBar.Color.RED, bar.color());
        assertEquals(BossBar.Overlay.NOTCHED_10, bar.overlay());

        alice.performCommand("hcb display bossbar off");
        server.getScheduler().performTicks(21);
        assertTrue(noBossBar(alice), "switched off by the player");
    }

    @Test
    void theBossBarShowsTheGracePeriodAndDisappearsOnDisable() throws IOException {
        configure(BOSS_BAR_ON, "grace-period: \"30m\"");
        PlayerMock alice = joined("Alice");
        server.getScheduler().performTicks(21);

        BossBar bar = onlyBossBar(alice);
        assertEquals("New player protection: 30m left", plain(bar.name()));
        assertEquals(BossBar.Color.GREEN, bar.color());

        server.getPluginManager().disablePlugin(plugin);
        assertTrue(noBossBar(alice));
    }

    @Test
    void displaysAreOffByDefault() {
        PlayerMock alice = joined("Alice");
        server.getScheduler().performTicks(21);
        assertNull(alice.nextActionBar());
        assertTrue(noBossBar(alice));
        assertFalse(plugin.settings().displays().anyEnabled());
        assertFalse(plugin.displays().running(alice.getUniqueId()), "no refresh loop while every display is off");
    }

    /** A reload that switches a display on starts the loops; one that switches it off ends them. */
    @Test
    void aReloadStartsAndEndsTheRefreshLoops() throws Exception {
        PlayerMock alice = joined("Alice");
        assertFalse(plugin.displays().running(alice.getUniqueId()));
        java.nio.file.Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        String original = java.nio.file.Files.readString(config);

        java.nio.file.Files.writeString(config, original.replace(BOSS_BAR_ON.replace("enabled: true",
                "enabled: false"), BOSS_BAR_ON).replace("grace-period: \"0\"", "grace-period: \"30m\""));
        console("hcb reload");
        await("the loop to start", () -> plugin.displays().running(alice.getUniqueId()));
        await("the boss bar", () -> !noBossBar(alice));

        java.nio.file.Files.writeString(config, original);
        console("hcb reload");
        await("the loop to end", () -> !plugin.displays().running(alice.getUniqueId()));
        assertTrue(noBossBar(alice));
    }
}
