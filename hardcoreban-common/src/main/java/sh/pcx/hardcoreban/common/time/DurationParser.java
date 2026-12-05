package sh.pcx.hardcoreban.common.time;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Parses ban lengths such as {@code 30m}, {@code 12h}, {@code 7d}, {@code 1d12h},
 * {@code 2w} or {@code permanent}.
 *
 * <p>All arithmetic is done in {@code long} with overflow checks. 1.1.x multiplied ints
 * ({@code amount * 60 * 60 * 1000}), which wrapped negative for anything above ~24.8 days
 * and produced bans that had already expired.
 */
public final class DurationParser {

    private static final Set<String> PERMANENT_WORDS =
            Set.of("permanent", "perm", "perma", "forever", "never", "-1");

    private DurationParser() {
    }

    /**
     * @throws IllegalArgumentException with a message fit to show to an admin
     */
    public static BanDuration parse(String input) {
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("duration is empty");
        }
        String text = input.trim().toLowerCase(Locale.ROOT);
        if (PERMANENT_WORDS.contains(text)) {
            return BanDuration.permanent();
        }

        long totalSeconds = 0;
        int i = 0;
        int length = text.length();
        boolean any = false;
        while (i < length) {
            char c = text.charAt(i);
            if (c == ' ' || c == ',') {
                i++;
                continue;
            }
            int numberStart = i;
            while (i < length && Character.isDigit(text.charAt(i))) {
                i++;
            }
            if (i == numberStart) {
                throw new IllegalArgumentException(
                        "'" + input + "' is not a duration: expected a number at position " + (numberStart + 1)
                                + " (examples: 30m, 12h, 7d, 1d12h, permanent)");
            }
            long amount;
            try {
                amount = Long.parseLong(text, numberStart, i, 10);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("'" + input + "' is too large");
            }
            while (i < length && text.charAt(i) == ' ') {
                i++;
            }
            int unitStart = i;
            while (i < length && Character.isLetter(text.charAt(i))) {
                i++;
            }
            if (i == unitStart) {
                throw new IllegalArgumentException(
                        "'" + input + "' is missing a unit after " + amount + " (use s, m, h, d or w)");
            }
            long unitSeconds = unitSeconds(text.substring(unitStart, i), input);
            try {
                totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(amount, unitSeconds));
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("'" + input + "' is too large; use 'permanent' instead");
            }
            any = true;
        }
        if (!any) {
            throw new IllegalArgumentException("duration is empty");
        }
        if (totalSeconds <= 0) {
            throw new IllegalArgumentException("'" + input + "' must be longer than zero");
        }
        if (totalSeconds > Long.MAX_VALUE / 1000) {
            throw new IllegalArgumentException("'" + input + "' is too large; use 'permanent' instead");
        }
        return BanDuration.of(Duration.ofSeconds(totalSeconds));
    }

    /**
     * Converts the 1.1.x {@code ban-duration: {unit, amount}} pair. Unknown units fall back to
     * hours, as 1.1.x did.
     */
    public static BanDuration fromLegacy(String unit, long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("ban-duration.amount must be positive, got " + amount);
        }
        boolean minutes = unit != null && unit.trim().equalsIgnoreCase("minutes");
        try {
            return BanDuration.of(minutes ? Duration.ofMinutes(amount) : Duration.ofHours(amount));
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("ban-duration.amount is too large: " + amount);
        }
    }

    private static long unitSeconds(String unit, String input) {
        return switch (unit) {
            case "s", "sec", "secs", "second", "seconds" -> 1L;
            case "m", "min", "mins", "minute", "minutes" -> 60L;
            case "h", "hr", "hrs", "hour", "hours" -> 3600L;
            case "d", "day", "days" -> 86_400L;
            case "w", "wk", "wks", "week", "weeks" -> 604_800L;
            default -> throw new IllegalArgumentException(
                    "'" + input + "' has an unknown unit '" + unit + "' (use s, m, h, d or w)");
        };
    }
}
