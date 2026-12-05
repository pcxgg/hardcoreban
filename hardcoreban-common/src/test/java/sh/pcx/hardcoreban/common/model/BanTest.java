package sh.pcx.hardcoreban.common.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class BanTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void expiryAndRemainingTime() {
        Ban ban = Ban.simple(ID, "Steve", 1_000, 5_000, BanSource.DEATH, null, null);
        assertFalse(ban.isExpired(4_999));
        assertTrue(ban.isExpired(5_000));
        assertEquals(2_000, ban.remainingMillis(3_000));
        assertEquals(0, ban.remainingMillis(9_000));
        assertEquals(4_000, ban.durationMillis());
        assertTrue(ban.keepsOut());
    }

    @Test
    void permanentNeverExpires() {
        Ban ban = Ban.simple(ID, "Steve", 1_000, Ban.PERMANENT, BanSource.ADMIN, "griefing", "console");
        assertTrue(ban.isPermanent());
        assertFalse(ban.isExpired(Long.MAX_VALUE - 1));
        assertEquals(Ban.PERMANENT, ban.remainingMillis(10));
        assertEquals(-1, ban.durationMillis());
    }

    @Test
    void spectatorBansDoNotKeepPlayersOut() {
        Ban ban = new Ban(ID, "Steve", 0, 10, BanSource.DEATH, BanMode.SPECTATOR, 2, null, null, null);
        assertFalse(ban.keepsOut());
        assertEquals(BanMode.SPECTATOR, ban.withExpiry(20).mode());
        assertEquals(2, ban.withExpiry(20).banLevel());
    }

    @Test
    void blankNameFallsBackToUuid() {
        assertEquals(ID.toString(), Ban.simple(ID, " ", 0, 1, BanSource.DEATH, null, null).name());
    }

    @Test
    void enumsParseLeniently() {
        assertEquals(BanSource.COMBAT_LOG, BanSource.parse("combat_log"));
        assertEquals(BanSource.OTHER, BanSource.parse("something-new"));
        assertEquals(LiftType.REVIVED, LiftType.parse("REVIVED"));
        assertEquals(LiftType.OTHER, LiftType.parse(null));
        assertEquals(BanMode.SPECTATOR, BanMode.parse("spectator"));
        assertEquals(BanMode.BAN, BanMode.parse("?"));
    }

    @Test
    void playerStatsCountsDeathsAndSurvival() {
        PlayerStats stats = PlayerStats.empty(ID, "Steve").withLifeStartedAt(1_000).withFirstJoin(1_000);
        assertEquals(3, stats.livesOr(3));
        stats = stats.withDeath(61_000, "LAVA");
        assertEquals(1, stats.deaths());
        assertEquals(60_000, stats.longestSurvivalMs());
        assertEquals(61_000, stats.lifeStartedAt());
        assertEquals("LAVA", stats.lastDeathCause());
        stats = stats.withDeath(71_000, "FALL");
        assertEquals(60_000, stats.longestSurvivalMs());
        assertEquals(1_000, stats.withFirstJoin(5_000).firstJoinAt());
        assertEquals(2, stats.withLives(2, 80_000).livesOr(3));
        assertEquals(Boolean.FALSE, stats.withActionBar(false).actionBar());
        assertTrue(stats.withPluginSpectator(true).pluginSpectator());
        assertTrue(stats.withReturnPending(true).returnPending());
    }
}
