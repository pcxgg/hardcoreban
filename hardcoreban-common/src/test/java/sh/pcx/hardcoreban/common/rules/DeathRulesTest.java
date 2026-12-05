package sh.pcx.hardcoreban.common.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.MapConfigSource;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.model.PlayerStats;

class DeathRulesTest {

    private static final long HOUR = Duration.ofHours(1).toMillis();
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long NOW = 1_000 * DAY;
    private static final UUID ID = UUID.randomUUID();

    /** Settings from dotted keys, like a parsed config.yml. */
    static PaperSettings settings(Object... pairs) {
        Map<String, Object> root = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            String[] parts = ((String) pairs[i]).split("\\.");
            Map<String, Object> node = root;
            for (int p = 0; p < parts.length - 1; p++) {
                @SuppressWarnings("unchecked")
                Map<String, Object> child = (Map<String, Object>) node.computeIfAbsent(parts[p], k -> new HashMap<>());
                node = child;
            }
            node.put(parts[parts.length - 1], pairs[i + 1]);
        }
        ConfigReader reader = new ConfigReader(new MapConfigSource(root));
        PaperSettings settings = PaperSettings.read(reader);
        assertEquals(List.of(), reader.problems());
        return settings;
    }

    private static PlayerStats fresh() {
        return PlayerStats.empty(ID, "Alice");
    }

    @Test
    void defaultsBanEveryDeathForTheConfiguredDuration() {
        PaperSettings settings = settings();
        DeathRules.Outcome outcome = DeathRules.decide(settings, null, fresh(), "MOB", "ENTITY_ATTACK", NOW);
        assertEquals(DeathRules.Result.BANNED, outcome.result());
        assertEquals(DAY, outcome.duration().toMillis());
        assertEquals(0, outcome.banLevel());
        assertEquals(-1, outcome.livesLeft());
        assertEquals(1, outcome.stats().deaths());
        assertEquals(1, outcome.stats().bans());
        assertEquals(PlayerStats.UNSET, outcome.stats().lives(), "lives untouched while off");
        assertEquals("ENTITY_ATTACK", outcome.stats().lastDeathCause());
    }

    @Test
    void livesAreSpentUntilTheLastOneBans() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 3);
        PlayerStats stats = fresh();

        DeathRules.Outcome first = DeathRules.decide(settings, null, stats, "MOB", "x", NOW);
        assertEquals(DeathRules.Result.LIFE_LOST, first.result());
        assertEquals(2, first.livesLeft());
        assertEquals(0, first.stats().bans());

        DeathRules.Outcome second = DeathRules.decide(settings, null, first.stats(), "MOB", "x", NOW + 1);
        assertEquals(1, second.livesLeft());

        DeathRules.Outcome third = DeathRules.decide(settings, null, second.stats(), "MOB", "x", NOW + 2);
        assertEquals(DeathRules.Result.BANNED, third.result());
        assertEquals(0, third.livesLeft());
        assertEquals(3, third.stats().lives(), "lives after ban default to the starting lives");
        assertEquals(3, third.stats().deaths());
        assertEquals(1, third.stats().bans());
    }

    @Test
    void livesAfterBanIsConfigurableAndCappedAtMax() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 1, "lives.max", 2,
                "lives.after-ban", 5);
        DeathRules.Outcome outcome = DeathRules.decide(settings, null, fresh(), "MOB", "x", NOW);
        assertTrue(outcome.banned());
        assertEquals(2, outcome.stats().lives());
    }

    @Test
    void adminSetZeroLivesBansOnTheNextDeath() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 3);
        DeathRules.Outcome outcome = DeathRules.decide(settings, null, fresh().withLives(0, NOW - 1), "MOB", "x", NOW);
        assertTrue(outcome.banned());
        assertEquals(0, outcome.livesLeft());
    }

    @Test
    void livesRegenerateOneStepPerIntervalUpToTheMaximum() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 3, "lives.max", 5,
                "lives.regeneration.every", "1d", "lives.regeneration.amount", 1);
        PlayerStats one = fresh().withLives(1, NOW);

        assertSame(one, DeathRules.regenerate(settings, null, one, NOW + DAY - 1));
        PlayerStats two = DeathRules.regenerate(settings, null, one, NOW + DAY + HOUR);
        assertEquals(2, two.lives());
        assertEquals(NOW + DAY, two.livesUpdatedAt(), "the partial interval is kept");
        PlayerStats max = DeathRules.regenerate(settings, null, one, NOW + 100 * DAY);
        assertEquals(5, max.lives());
        assertEquals(NOW + 100 * DAY, max.livesUpdatedAt());
    }

    @Test
    void regenerationCountsBeforeTheDeath() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 2,
                "lives.regeneration.every", "1d");
        PlayerStats one = fresh().withLives(1, NOW);
        DeathRules.Outcome outcome = DeathRules.decide(settings, null, one, "MOB", "x", NOW + DAY);
        assertEquals(DeathRules.Result.LIFE_LOST, outcome.result());
        assertEquals(1, outcome.livesLeft());
    }

    @Test
    void theLadderEscalatesAndStopsAtTheMaximumLevel() {
        PaperSettings settings = settings("escalation.mode", "ladder", "escalation.ladder", List.of("1h", "6h", "1d"),
                "escalation.decay-after", "0", "escalation.max-level", 4);
        PlayerStats stats = fresh();
        long[] expected = {HOUR, 6 * HOUR, DAY, DAY, DAY};
        int[] levels = {1, 2, 3, 4, 4};
        for (int i = 0; i < expected.length; i++) {
            DeathRules.Outcome outcome = DeathRules.decide(settings, null, stats, "MOB", "x", NOW + i * 10 * DAY);
            assertEquals(expected[i], outcome.duration().toMillis(), "ban " + (i + 1));
            assertEquals(levels[i], outcome.banLevel());
            stats = outcome.stats();
        }
    }

    @Test
    void theLevelDecaysOneStepPerPeriodWithoutADeath() {
        PaperSettings settings = settings("escalation.mode", "ladder", "escalation.ladder",
                List.of("1h", "6h", "1d", "7d"), "escalation.decay-after", "7d");
        PlayerStats level3 = fresh().withBanLevel(3).withDeath(NOW, "x");

        assertEquals(3, DeathRules.decayedLevel(settings.escalation(), level3, NOW + 7 * DAY - 1));
        assertEquals(2, DeathRules.decayedLevel(settings.escalation(), level3, NOW + 7 * DAY));
        assertEquals(0, DeathRules.decayedLevel(settings.escalation(), level3, NOW + 365 * DAY));

        DeathRules.Outcome afterTwoWeeks = DeathRules.decide(settings, null, level3, "MOB", "x", NOW + 14 * DAY);
        assertEquals(2, afterTwoWeeks.banLevel(), "decayed to 1, then this ban makes it 2");
        assertEquals(6 * HOUR, afterTwoWeeks.duration().toMillis());
    }

    @Test
    void aDeathThatOnlyCostsALifeStillResetsTheDecayClock() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 3,
                "escalation.mode", "ladder", "escalation.decay-after", "7d");
        PlayerStats stats = fresh().withBanLevel(2).withDeath(NOW, "x");
        DeathRules.Outcome outcome = DeathRules.decide(settings, null, stats, "MOB", "x", NOW + 8 * DAY);
        assertEquals(DeathRules.Result.LIFE_LOST, outcome.result());
        assertEquals(1, outcome.stats().banLevel(), "decayed level stored");
        assertEquals(NOW + 8 * DAY, outcome.stats().lastDeathAt());
    }

    @Test
    void constantModeIgnoresTheLevel() {
        PaperSettings settings = settings("ban-duration", "2h");
        DeathRules.Outcome outcome = DeathRules.decide(settings, null, fresh().withBanLevel(5), "MOB", "x", NOW);
        assertEquals(2 * HOUR, outcome.duration().toMillis());
        assertEquals(0, outcome.banLevel());
        assertEquals(5, outcome.stats().banLevel(), "the stored level is kept for a later switch to ladder");
    }

    @Test
    void theHighestPriorityRankWinsAndOverridesLengthAndLives() {
        PaperSettings settings = settings(
                "lives.enabled", true, "lives.starting", 1,
                "ranks.vip.priority", 10, "ranks.vip.ban-duration", "1h", "ranks.vip.lives", 3,
                "ranks.mvp.priority", 20, "ranks.mvp.ban-duration", "10m",
                "ranks.staff.priority", 5, "ranks.staff.ladder", List.of("1m"));
        assertEquals(List.of("mvp", "vip", "staff"), settings.ranks().stream().map(RankSettings::name).toList());

        Set<String> held = Set.of("hardcoreban.rank.vip", "hardcoreban.rank.staff");
        RankSettings rank = DeathRules.rank(settings.ranks(), held::contains);
        assertEquals("vip", rank.name());
        assertNull(DeathRules.rank(settings.ranks(), permission -> false));

        DeathRules.Outcome first = DeathRules.decide(settings, rank, fresh(), "MOB", "x", NOW);
        assertEquals(DeathRules.Result.LIFE_LOST, first.result(), "the rank gives 3 lives");
        assertEquals(2, first.livesLeft());
        DeathRules.Outcome ban = DeathRules.decide(settings, null, fresh(), "MOB", "x", NOW);
        assertEquals(DAY, ban.duration().toMillis());
        assertEquals(HOUR, DeathRules.banDuration(settings, rank, 0).toMillis());
    }

    @Test
    void rankLaddersApplyInLadderMode() {
        PaperSettings settings = settings("escalation.mode", "ladder",
                "ranks.vip.ladder", List.of("5m", "10m"), "ranks.vip.ban-duration", "1h");
        RankSettings vip = settings.ranks().get(0);
        assertEquals(Duration.ofMinutes(10).toMillis(), DeathRules.banDuration(settings, vip, 2).toMillis());
        assertEquals(HOUR, DeathRules.banDuration(settings, null, 1).toMillis());
    }

    @Test
    void filteredCausesAndTheGracePeriodCostNothing() {
        PaperSettings settings = settings("death-causes.void", false, "grace-period", "30m");
        DeathRules.Outcome voidDeath = DeathRules.decide(settings, null, fresh(), "VOID", "VOID", NOW);
        assertEquals(DeathRules.Result.CAUSE_IGNORED, voidDeath.result());
        assertFalse(voidDeath.counted());

        PlayerStats newcomer = fresh().withFirstJoin(NOW - Duration.ofMinutes(10).toMillis());
        DeathRules.Outcome grace = DeathRules.decide(settings, null, newcomer, "MOB", "x", NOW);
        assertEquals(DeathRules.Result.GRACE, grace.result());
        assertSame(newcomer, grace.stats());
        assertEquals(Duration.ofMinutes(20).toMillis(), DeathRules.graceLeftMs(settings, newcomer, NOW));

        PlayerStats veteran = fresh().withFirstJoin(NOW - HOUR);
        assertTrue(DeathRules.decide(settings, null, veteran, "MOB", "x", NOW).banned());
        assertTrue(DeathRules.decide(settings, null, fresh(), "MOB", "x", NOW).banned(),
                "an unknown first join gets no grace");
    }

    @Test
    void killersGainALifeUpToTheirMaximum() {
        PaperSettings settings = settings("lives.enabled", true, "lives.starting", 2, "lives.max", 3,
                "lives.killer-reward.enabled", true);
        PlayerStats killer = DeathRules.rewardKiller(settings, null, fresh(), NOW);
        assertEquals(3, killer.lives());
        assertSame(killer, DeathRules.rewardKiller(settings, null, killer, NOW + 1), "already at the maximum");
        assertEquals(Duration.ofHours(1).toMillis(), settings.killerReward().cooldownMs());
    }

    @Test
    void badSectionsAreReported() {
        Map<String, Object> root = new HashMap<>();
        root.put("escalation", Map.of("mode", "spiral", "ladder", List.of("1h", "nope")));
        root.put("lives", Map.of("starting", 5, "max", 2));
        root.put("ranks", Map.of("bad name", Map.of("priority", 1)));
        root.put("grace-period", "soon");
        ConfigReader reader = new ConfigReader(new MapConfigSource(root));
        PaperSettings settings = PaperSettings.read(reader);
        assertEquals(5, reader.problems().size(), reader.problems().toString());
        assertFalse(settings.escalation().ladder());
        assertEquals(1, settings.escalation().steps().size());
        assertEquals(5, settings.lives().max());
        assertEquals(List.of(), settings.ranks());
        assertEquals(0, settings.gracePeriodMs());
    }
}
