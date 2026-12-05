package sh.pcx.hardcoreban.common.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.stats.Leaderboards.Category;
import sh.pcx.hardcoreban.common.stats.Leaderboards.Entry;

class LeaderboardsTest {

    private static final long HOUR = 3_600_000L;

    private static PlayerStats player(String name, int deaths, int bans, long longest, long lifeStartedAt) {
        PlayerStats stats = PlayerStats.empty(UUID.nameUUIDFromBytes(name.getBytes()), name);
        for (int i = 0; i < deaths; i++) {
            stats = stats.withDeath(1, "LAVA");
        }
        for (int i = 0; i < bans; i++) {
            stats = stats.withBanCounted();
        }
        return new PlayerStats(stats.uuid(), name, stats.lives(), 0, 0, 0, null, lifeStartedAt, longest,
                stats.deaths(), stats.bans(), 0, false, false, null, null);
    }

    @Test
    void deathsAreRankedHighestFirstWithTiesByName() {
        List<PlayerStats> all = List.of(player("carol", 2, 0, 0, 0), player("Alice", 5, 0, 0, 0),
                player("bob", 2, 0, 0, 0), player("dave", 0, 0, 0, 0));

        List<Entry> top = Leaderboards.top(all, Category.DEATHS, 0, uuid -> false);

        assertEquals(List.of("Alice", "bob", "carol"), top.stream().map(Entry::name).toList(),
                "nobody with zero deaths");
        assertEquals(List.of(1, 2, 3), top.stream().map(Entry::rank).toList());
        assertEquals(5, top.get(0).value());
    }

    @Test
    void survivalCountsTheLifeInProgressUnlessBanned() {
        long now = 100 * HOUR;
        PlayerStats veteran = player("veteran", 1, 0, 10 * HOUR, now - 2 * HOUR);
        PlayerStats runner = player("runner", 0, 0, 0, now - 20 * HOUR);
        PlayerStats bannedOne = player("banned", 1, 1, 3 * HOUR, now - 50 * HOUR);

        List<Entry> top = Leaderboards.top(List.of(veteran, runner, bannedOne), Category.SURVIVAL, now,
                uuid -> uuid.equals(bannedOne.uuid()));

        assertEquals(List.of("runner", "veteran", "banned"), top.stream().map(Entry::name).toList());
        assertEquals(20 * HOUR, top.get(0).value());
        assertEquals(10 * HOUR, top.get(1).value());
        assertEquals(3 * HOUR, top.get(2).value(), "a banned player's current 'life' is not counted");
    }

    @Test
    void bansAndPaging() {
        List<PlayerStats> all = new java.util.ArrayList<>();
        for (int i = 0; i < 23; i++) {
            all.add(player("p" + (char) ('a' + i), 0, 30 - i, 0, 0));
        }
        List<Entry> top = Leaderboards.top(all, Category.BANS, 0, uuid -> false);

        assertEquals(3, Leaderboards.pages(top.size(), 10));
        assertEquals(10, Leaderboards.page(top, 1, 10).size());
        assertEquals("pu", Leaderboards.page(top, 3, 10).get(0).name());
        assertEquals(3, Leaderboards.page(top, 99, 10).size(), "clamped to the last page");
        assertTrue(Leaderboards.page(List.of(), 1, 10).isEmpty());
        assertEquals(1, Leaderboards.pages(0, 10));
    }

    @Test
    void categoriesParseCaseInsensitively() {
        assertEquals(Optional.of(Category.SURVIVAL), Category.parse(" Survival"));
        assertEquals(Optional.empty(), Category.parse("kills"));
        assertEquals("deaths", Category.DEATHS.key());
    }
}
