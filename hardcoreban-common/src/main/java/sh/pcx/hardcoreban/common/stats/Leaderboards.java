package sh.pcx.hardcoreban.common.stats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import sh.pcx.hardcoreban.common.model.PlayerStats;

/**
 * Top lists over the cached player data. Pure functions: the caller passes the players and
 * the clock, so the lists can be built on any thread without touching the database.
 */
public final class Leaderboards {

    public enum Category {
        /** Counted hardcore deaths. */
        DEATHS,
        /** Longest life: the longest finished life, or the life in progress if it is longer. */
        SURVIVAL,
        /** Hardcore bans received. */
        BANS;

        /** The lower-case name used in commands and placeholders. */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Optional<Category> parse(String text) {
            if (text != null) {
                for (Category category : values()) {
                    if (category.key().equalsIgnoreCase(text.trim())) {
                        return Optional.of(category);
                    }
                }
            }
            return Optional.empty();
        }
    }

    /**
     * @param rank  1-based position
     * @param value deaths or bans, or milliseconds for {@link Category#SURVIVAL}
     */
    public record Entry(int rank, UUID uuid, String name, long value) {
    }

    private Leaderboards() {
    }

    /**
     * The whole list for {@code category}, best first; players with nothing to show (value 0)
     * are left out. Ties keep the alphabetical order of the names.
     *
     * @param banned whether a player is banned now; a banned player's life in progress does
     *               not count, as they are not alive
     */
    public static List<Entry> top(Collection<PlayerStats> players, Category category, long now,
                                  Predicate<UUID> banned) {
        record Scored(PlayerStats stats, long value) {
        }
        List<Scored> scored = new ArrayList<>();
        for (PlayerStats stats : players) {
            long value = value(stats, category, now, banned.test(stats.uuid()));
            if (value > 0) {
                scored.add(new Scored(stats, value));
            }
        }
        scored.sort(Comparator.comparingLong(Scored::value).reversed()
                .thenComparing(s -> name(s.stats()), String.CASE_INSENSITIVE_ORDER));
        List<Entry> out = new ArrayList<>(scored.size());
        for (int i = 0; i < scored.size(); i++) {
            Scored s = scored.get(i);
            out.add(new Entry(i + 1, s.stats().uuid(), name(s.stats()), s.value()));
        }
        return out;
    }

    /** The value a player is ranked by. */
    public static long value(PlayerStats stats, Category category, long now, boolean banned) {
        return switch (category) {
            case DEATHS -> stats.deaths();
            case BANS -> stats.bans();
            case SURVIVAL -> longestLifeMs(stats, now, banned);
        };
    }

    /** The longest life so far, counting the one in progress unless the player is banned. */
    public static long longestLifeMs(PlayerStats stats, long now, boolean banned) {
        long current = banned ? 0 : stats.currentSurvivalMs(now);
        return Math.max(stats.longestSurvivalMs(), current);
    }

    /** One page of {@code entries}; {@code page} is 1-based and clamped to the last page. */
    public static List<Entry> page(List<Entry> entries, int page, int pageSize) {
        if (entries.isEmpty()) {
            return List.of();
        }
        int last = pages(entries.size(), pageSize);
        int p = Math.max(1, Math.min(page, last));
        return entries.subList((p - 1) * pageSize, Math.min(entries.size(), p * pageSize));
    }

    public static int pages(int count, int pageSize) {
        return Math.max(1, (count + pageSize - 1) / pageSize);
    }

    private static String name(PlayerStats stats) {
        return stats.name() == null ? stats.uuid().toString() : stats.name();
    }
}
