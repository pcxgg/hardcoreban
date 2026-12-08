package sh.pcx.hardcoreban.common.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import sh.pcx.hardcoreban.common.time.BanDuration;

/**
 * One entry of the {@code ranks} section. A player with the permission
 * {@code hardcoreban.rank.<name>} gets the rank; with several, the highest priority wins.
 *
 * @param banDuration replaces {@code ban-duration} in constant mode; null = not set
 * @param ladder      replaces {@code escalation.ladder} in ladder mode; empty = not set
 * @param lives       replaces both the starting and the maximum lives; 0 = not set
 */
public record RankSettings(String name, int priority, BanDuration banDuration, List<BanDuration> ladder,
                           int lives) {

    public static final String PERMISSION_PREFIX = "hardcoreban.rank.";
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]+");

    public String permission() {
        return PERMISSION_PREFIX + name;
    }

    /** Highest priority first. */
    static List<RankSettings> read(ConfigReader reader) {
        List<RankSettings> ranks = new ArrayList<>();
        for (String key : reader.keys("ranks")) {
            String name = key.toLowerCase(Locale.ROOT);
            if (!NAME.matcher(name).matches()) {
                reader.problem("ranks." + key + ": rank names may only use letters, digits, - and _; ignoring it");
                continue;
            }
            if (!reader.isSection("ranks." + key)) {
                reader.problem("ranks." + key + ": expected a section with priority, ban-duration, ladder or lives; "
                        + "ignoring it");
                continue;
            }
            String base = "ranks." + key + ".";
            BanDuration duration = reader.has(base + "ban-duration") ? reader.duration(base + "ban-duration", "24h")
                    : null;
            List<BanDuration> ladder = reader.durationList(base + "ladder", List.of());
            int lives = reader.has(base + "lives") ? reader.integer(base + "lives", 0, 1, 1000) : 0;
            ranks.add(new RankSettings(name, reader.integer(base + "priority", 0, -1_000_000, 1_000_000),
                    duration, List.copyOf(ladder), lives));
        }
        ranks.sort(Comparator.comparingInt(RankSettings::priority).reversed());
        return List.copyOf(ranks);
    }
}
