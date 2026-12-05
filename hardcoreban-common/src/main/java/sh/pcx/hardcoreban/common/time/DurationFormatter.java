package sh.pcx.hardcoreban.common.time;

import sh.pcx.hardcoreban.common.model.Ban;

/** Renders millisecond spans for players ("1d 2h 3m") and for config files ("1d2h3m"). */
public final class DurationFormatter {

    /**
     * The words a span is written with: a suffix per unit (after the number, so "d" gives "1d"
     * and " Tage" gives "1 Tage") and the word for a permanent ban.
     */
    public record Units(String day, String hour, String minute, String second, String permanent) {

        /** "1d 2h", "permanent": the units {@link DurationParser} reads. */
        public static final Units ENGLISH = new Units("d", "h", "m", "s", "permanent");
    }

    private DurationFormatter() {
    }

    /**
     * Human-readable remaining/total time. Rounds up to whole seconds so a fresh 24 h ban
     * reads "1d" rather than "23h 59m 59s"; shows at most the three largest units.
     */
    public static String format(long millis) {
        return format(millis, Units.ENGLISH);
    }

    /** {@link #format(long)} in the given units, for players in another language. */
    public static String format(long millis, Units units) {
        if (millis == Ban.PERMANENT || millis < 0) {
            return units.permanent();
        }
        return render(millis, " ", 3, units);
    }

    /** Lossless-to-the-second form that {@link DurationParser#parse} accepts. */
    public static String compact(long millis) {
        if (millis == Ban.PERMANENT || millis < 0) {
            return "permanent";
        }
        return render(millis, "", Integer.MAX_VALUE, Units.ENGLISH);
    }

    private static String render(long millis, String separator, int maxUnits, Units names) {
        long seconds = millis / 1000 + (millis % 1000 == 0 ? 0 : 1);
        if (seconds <= 0) {
            return "0" + names.second();
        }
        long[] amounts = {seconds / 86_400, seconds % 86_400 / 3600, seconds % 3600 / 60, seconds % 60};
        String[] units = {names.day(), names.hour(), names.minute(), names.second()};
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (int i = 0; i < amounts.length && used < maxUnits; i++) {
            if (amounts[i] > 0) {
                if (out.length() > 0) {
                    out.append(separator);
                }
                out.append(amounts[i]).append(units[i]);
                used++;
            }
        }
        return out.toString();
    }
}
