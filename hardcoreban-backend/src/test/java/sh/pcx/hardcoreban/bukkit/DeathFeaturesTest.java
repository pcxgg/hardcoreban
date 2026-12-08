package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreBanEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreLifeLostEvent;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.PlayerStats;

/** Lives, escalation, ranks, killer rewards, grace period, cause filters and combat log. */
class DeathFeaturesTest extends PluginTestSupport {

    private static final long HOUR = Duration.ofHours(1).toMillis();

    private void configure(UnaryOperator<String> edit) throws IOException {
        restartWithConfig(edit);
        awaitLoaded();
    }

    private static UnaryOperator<String> lives(int starting, int max) {
        return config -> config
                .replace("lives:\n  enabled: false", "lives:\n  enabled: true")
                .replace("  starting: 3\n", "  starting: " + starting + "\n")
                .replace("  max: 3\n", "  max: " + max + "\n");
    }

    private PlayerStats stats(PlayerMock player) {
        return plugin.service().stats(player.getUniqueId()).orElseThrow();
    }

    /** A joined player whose first join has been recorded. */
    private PlayerMock joined(String name) {
        PlayerMock player = join(name);
        await(name + "'s record", () -> plugin.service().stats(player.getUniqueId()).isPresent());
        return player;
    }

    // ------------------------------------------------------------------ lives

    @Test
    void livesAreSpentBeforeTheLastDeathBans() throws IOException {
        configure(lives(2, 2));
        PlayerMock alice = joined("Alice");

        alice.setHealth(0);

        assertFalse(banned(alice.getUniqueId()));
        assertEquals(1, stats(alice).lives());
        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
        assertTrue(lines(alice).contains("You lost a life! This is your last life: the next death bans you."));
        server.getPluginManager().assertEventFired("life lost", PlayerHardcoreLifeLostEvent.class,
                event -> event.getPlayer() == alice && event.getLivesLeft() == 1 && !event.isLastLife());
        server.getScheduler().performTicks(80);
        assertTrue(alice.isOnline());

        alice.respawn();
        alice.setHealth(0);

        Ban ban = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(BanSource.DEATH, ban.source());
        assertEquals(2, stats(alice).lives(), "lives after the ban default to the starting lives");
        assertEquals(2, stats(alice).deaths());
        assertEquals(1, stats(alice).bans());
        server.getPluginManager().assertEventFired("last life", PlayerHardcoreLifeLostEvent.class,
                event -> event.getLivesLeft() == 0 && event.isLastLife());
    }

    /** Another plugin cancels the ban of a last-life death: no life is lost, no event, no hook. */
    @Test
    void aCancelledLastLifeBanFiresNoLifeLost() throws IOException {
        configure(config -> lives(1, 1).apply(config)
                .replace("  on-life-lost: []", "  on-life-lost:\n    - \"recordlife {player}\""));
        PlayerMock alice = joined("Alice");
        List<String> order = new ArrayList<>();
        server.getCommandMap().register("test", new org.bukkit.command.Command("recordlife") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
                order.add("hook");
                return true;
            }
        });
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onBan(PlayerHardcoreBanEvent event) {
                order.add("ban");
                event.setCancelled(true);
            }

            @EventHandler
            public void onLifeLost(PlayerHardcoreLifeLostEvent event) {
                order.add("life lost");
            }
        }, plugin);

        alice.setHealth(0);
        server.getScheduler().performTicks(80);

        assertEquals(List.of("ban"), order, "no life-lost event and no on-life-lost hook");
        assertFalse(banned(alice.getUniqueId()));
        assertEquals(1, sh.pcx.hardcoreban.common.rules.DeathRules.lives(plugin.settings(), null, stats(alice)),
                "the life is kept");
    }

    /** Not cancelled: the ban event comes first, then the life-lost event. */
    @Test
    void theLastLifeIsLostAfterTheBanEvent() throws IOException {
        configure(lives(1, 1));
        PlayerMock alice = joined("Alice");
        List<String> order = new ArrayList<>();
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onBan(PlayerHardcoreBanEvent event) {
                order.add("ban");
            }

            @EventHandler
            public void onLifeLost(PlayerHardcoreLifeLostEvent event) {
                order.add("life lost");
            }
        }, plugin);

        alice.setHealth(0);

        assertEquals(List.of("ban", "life lost"), order);
        assertTrue(banned(alice.getUniqueId()));
    }

    @Test
    void aRespawnAfterALostLifeUndoesTheServersHardcoreSpectator() throws IOException {
        configure(lives(3, 3));
        PlayerMock alice = joined("Alice");
        alice.setHealth(0);
        // What a server in vanilla hardcore mode does on respawn.
        alice.respawn();
        alice.setGameMode(GameMode.SPECTATOR);

        server.getScheduler().performTicks(2);

        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
    }

    @Test
    void livesCommandShowsAndChangesLivesWithinTheMaximum() throws IOException {
        configure(lives(3, 5));
        PlayerMock alice = joined("Alice");
        consoleLines();

        console("hcb lives Alice");
        assertEquals(List.of("Alice has 3 of 5 lives (ban level 0)"), consoleLines());

        console("hcb lives Alice remove 2");
        assertEquals(List.of("Alice now has 1 of 5 lives."), consoleLines());
        assertEquals(1, stats(alice).lives());

        console("hcb lives Alice add 10");
        assertEquals(List.of("Alice now has 5 of 5 lives."), consoleLines());

        console("hcb lives Alice set 0");
        assertEquals(List.of("Alice now has 0 of 5 lives."), consoleLines());
        assertEquals(0, stats(alice).lives());
        alice.setHealth(0);
        assertTrue(banned(alice.getUniqueId()), "zero lives: the next death bans");

        console("hcb lives Alice set many");
        assertEquals(List.of("'many' is not a whole number."), consoleLines());
    }

    @Test
    void livesCommandSaysWhenLivesAreOff() {
        joined("Alice");
        consoleLines();
        console("hcb lives Alice");
        assertEquals(List.of("Lives are switched off (lives.enabled in config.yml)."), consoleLines());
    }

    // ------------------------------------------------------------------ escalation and ranks

    @Test
    void theLadderLengthensEachBan() throws IOException {
        configure(config -> config.replace("mode: \"constant\"", "mode: \"ladder\""));
        PlayerMock alice = joined("Alice");

        alice.setHealth(0);
        Ban first = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(HOUR, first.durationMillis());
        assertEquals(1, first.banLevel());

        plugin.enforcement().pardon(alice.getUniqueId(), "test", null);
        alice.setHealth(20);
        alice.setHealth(0);
        Ban second = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(6 * HOUR, second.durationMillis());
        assertEquals(2, second.banLevel());
        assertEquals(2, stats(alice).banLevel());
    }

    @Test
    void aRankPermissionSetsTheBanLengthAndOperatorsDoNotGetIt() throws IOException {
        configure(config -> config.replace("ranks: {}",
                "ranks:\n  vip:\n    priority: 10\n    ban-duration: \"10m\"\n  mvp:\n    priority: 20\n"
                        + "    ban-duration: \"5m\""));
        PlayerMock vip = joined("Vip");
        vip.addAttachment(plugin, "hardcoreban.rank.vip", true);
        PlayerMock op = joined("Op");
        op.setOp(true);

        vip.setHealth(0);
        op.setHealth(0);

        assertEquals(Duration.ofMinutes(10).toMillis(),
                plugin.service().activeBan(vip.getUniqueId()).orElseThrow().durationMillis());
        assertEquals(24 * HOUR, plugin.service().activeBan(op.getUniqueId()).orElseThrow().durationMillis());
    }

    // ------------------------------------------------------------------ killer reward

    @Test
    void aKillerGainsALifeOncePerVictimWithinTheCooldown() throws IOException {
        configure(config -> lives(2, 5).apply(config)
                .replace("killer-reward:\n    enabled: false", "killer-reward:\n    enabled: true"));
        PlayerMock alice = joined("Alice");
        PlayerMock bob = joined("Bob");

        alice.setKiller(bob);
        alice.setHealth(0);
        await("Bob's reward", () -> stats(bob).lives() == 3);
        await("the death record", () -> deaths(alice.getUniqueId()).size() == 1);
        assertTrue(deaths(alice.getUniqueId()).get(0).killerRewarded());
        // The message is sent from the player's own scheduler after the reward is stored, so it can
        // arrive a moment after the stored lives change; wait for it instead of reading at once.
        await("Bob's reward message",
                () -> lines(bob).contains("You gained a life for killing Alice! 3 of 5 lives."));

        alice.respawn();
        alice.setKiller(bob);
        alice.setHealth(0);
        assertTrue(banned(alice.getUniqueId()), "Alice's second and last life");
        await("the second death record", () -> deaths(alice.getUniqueId()).size() == 2);
        assertFalse(deaths(alice.getUniqueId()).get(0).killerRewarded(), "within the cooldown");
        assertEquals(3, stats(bob).lives());
    }

    private List<DeathRecord> deaths(UUID uuid) {
        awaitSaved();
        return plugin.service().deaths(uuid, 10).join();
    }

    // ------------------------------------------------------------------ grace and filters

    @Test
    void deathsInTheGracePeriodDoNotCount() throws IOException {
        configure(config -> config.replace("grace-period: \"0\"", "grace-period: \"30m\""));
        PlayerMock alice = joined("Alice");

        alice.setHealth(0);

        assertFalse(banned(alice.getUniqueId()));
        assertEquals(0, stats(alice).deaths());
        assertTrue(lines(alice).stream().anyMatch(line -> line.startsWith("This death did not count")));
    }

    @Test
    void filteredDeathCausesDoNotCount() throws IOException {
        configure(config -> config.replace("  other: true", "  other: false"));
        PlayerMock alice = joined("Alice");

        alice.setHealth(0);
        assertFalse(banned(alice.getUniqueId()), "no damage cause: OTHER, which is off");

        alice.setHealth(20);
        Zombie zombie = (Zombie) world.spawnEntity(alice.getLocation(), EntityType.ZOMBIE);
        alice.simulateDamage(100, zombie);
        assertTrue(banned(alice.getUniqueId()), "a mob death still counts");
    }

    // ------------------------------------------------------------------ combat log

    private static final UnaryOperator<String> COMBAT_LOG =
            config -> config.replace("combat-log:\n  enabled: false", "combat-log:\n  enabled: true");

    @Test
    void leavingInCombatCountsAsADeath() throws IOException {
        configure(COMBAT_LOG);
        PlayerMock alice = joined("Alice");
        PlayerMock bob = joined("Bob");

        alice.simulateDamage(1, bob);
        assertTrue(lines(alice).contains("You are in combat! Leaving within 15s counts as a death."));
        alice.disconnect();

        Ban ban = plugin.service().activeBan(alice.getUniqueId()).orElseThrow();
        assertEquals(BanSource.COMBAT_LOG, ban.source());
        assertEquals("COMBAT_LOG", ban.death().cause());
        assertFalse(stats(alice).pluginSpectator(), "nothing to restore for a combat logger");
        assertEquals(1, stats(alice).deaths());
    }

    @Test
    void aKickIsNotACombatLog() throws IOException {
        configure(COMBAT_LOG);
        PlayerMock alice = joined("Alice");
        PlayerMock bob = joined("Bob");

        alice.simulateDamage(1, bob);
        alice.kick();
        alice.disconnect();

        assertFalse(banned(alice.getUniqueId()));
    }

    @Test
    void mobsOnlyTagWhenIncludedAndOtherWorldsNever() throws IOException {
        configure(COMBAT_LOG);
        PlayerMock alice = joined("Alice");
        Zombie zombie = (Zombie) world.spawnEntity(alice.getLocation(), EntityType.ZOMBIE);
        alice.simulateDamage(1, zombie);
        assertFalse(plugin.combat().active(alice.getUniqueId()).isPresent());

        PlayerMock bob = joined("Bob");
        PlayerMock carol = joined("Carol");
        carol.teleport(new Location(lobby, 0, 64, 0));
        carol.simulateDamage(1, bob);
        assertFalse(plugin.combat().active(carol.getUniqueId()).isPresent(), "lobby is not hardcore");

        configure(config -> COMBAT_LOG.apply(config).replace("include-mobs: false", "include-mobs: true"));
        alice.simulateDamage(1, zombie);
        assertTrue(plugin.combat().active(alice.getUniqueId()).isPresent());
    }

    @Test
    void combatLogIsOffByDefault() {
        PlayerMock alice = joined("Alice");
        PlayerMock bob = joined("Bob");
        alice.simulateDamage(1, bob);
        alice.disconnect();
        assertFalse(banned(alice.getUniqueId()));
    }
}
