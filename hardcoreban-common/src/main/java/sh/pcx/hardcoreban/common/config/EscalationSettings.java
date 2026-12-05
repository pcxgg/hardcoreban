package sh.pcx.hardcoreban.common.config;

import java.util.List;
import java.util.Locale;
import sh.pcx.hardcoreban.common.time.BanDuration;
import sh.pcx.hardcoreban.common.time.DurationParser;

/**
 * The {@code escalation} section.
 *
 * @param ladder       true: the n-th ban in a row lasts the n-th step; false ("constant"):
 *                     every ban lasts {@code ban-duration}
 * @param steps        ban lengths by level, level 1 first; never empty
 * @param decayAfterMs each full period without a counted death lowers the level by one;
 *                     0 = never
 * @param maxLevel     highest level; levels past the last step repeat the last step
 */
public record EscalationSettings(boolean ladder, List<BanDuration> steps, long decayAfterMs, int maxLevel) {

    private static final List<String> DEFAULT_STEPS = List.of("1h", "6h", "1d", "7d");

    static EscalationSettings read(ConfigReader reader, BanDuration banDuration) {
        String mode = reader.string("escalation.mode", "constant").trim().toLowerCase(Locale.ROOT);
        boolean ladder = switch (mode) {
            case "ladder" -> true;
            case "constant" -> false;
            default -> {
                reader.problem("escalation.mode: '" + mode + "' is not constant or ladder, using constant");
                yield false;
            }
        };
        List<BanDuration> steps = reader.durationList("escalation.ladder",
                DEFAULT_STEPS.stream().map(DurationParser::parse).toList());
        if (steps.isEmpty()) {
            if (ladder) {
                reader.problem("escalation.ladder: no usable steps, every ban lasts ban-duration");
            }
            steps = List.of(banDuration);
        }
        long decay = reader.millisOrOff("escalation.decay-after", "7d");
        if (decay == Long.MAX_VALUE) {
            decay = 0;
        }
        int maxLevel = reader.integer("escalation.max-level", 0, 0, 1000);
        return new EscalationSettings(ladder, List.copyOf(steps), decay, maxLevel == 0 ? steps.size() : maxLevel);
    }

    /** The ban length for {@code level} (1-based) from {@code ladder}, repeating its last step. */
    public static BanDuration step(List<BanDuration> ladder, int level) {
        return ladder.get(Math.max(0, Math.min(level, ladder.size()) - 1));
    }
}
