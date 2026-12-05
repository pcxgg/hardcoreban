package sh.pcx.hardcoreban.common.time;

import sh.pcx.hardcoreban.common.model.Ban;

/** Renders millisecond spans for players ("1d 2h 3m") and for config files ("1d2h3m"). */
public final class DurationFormatter {

    private DurationFormatter() {
    }

    /**
     * Human-readable remaining/total time. Rounds up to whole seconds so a fresh 24 h ban
     * reads "1d" rather than "23h 59m 59s"; shows at most the three largest units.
     */
    public static String format(long millis) {
        if (millis == Ban.PERMANENT || millis < 0) {
            return "permanent";
        }
        return render(millis, " ", 3);
    }

    /** Lossless-to-the-second form that {@link DurationParser#parse} accepts. */
    public static String compact(long millis) {
        if (millis == Ban.PERMANENT || millis < 0) {
            return "permanent";
        }
        return render(millis, "", Integer.MAX_VALUE);
    }

    private static String render(long millis, String separator, int maxUnits) {
        long seconds = millis / 1000 + (millis % 1000 == 0 ? 0 : 1);
        if (seconds <= 0) {
            return "0s";
        }
        long[] amounts = {seconds / 86_400, seconds % 86_400 / 3600, seconds % 3600 / 60, seconds % 60};
        String[] units = {"d", "h", "m", "s"};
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
