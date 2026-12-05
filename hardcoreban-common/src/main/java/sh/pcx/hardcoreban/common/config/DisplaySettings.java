package sh.pcx.hardcoreban.common.config;

import java.util.Locale;
import java.util.Set;

/**
 * The {@code displays} section: the action-bar lives counter and the boss bar for countdowns.
 * Both are off by default; a player can switch either off for themselves with
 * {@code /hardcoreban display}.
 *
 * @param updateTicks how often the displays are refreshed
 * @param actionBar   lives counter above the hotbar (only while lives are on)
 * @param bossBar     master switch for the boss bar
 * @param spectator   boss bar for the time left as a spectator (spectator mode)
 * @param combat      boss bar for the combat tag
 * @param grace       boss bar for the new-player grace period
 */
public record DisplaySettings(int updateTicks, boolean actionBar, boolean bossBar, Bar spectator, Bar combat,
                              Bar grace) {

    public static final Set<String> COLORS = Set.of("PINK", "BLUE", "RED", "GREEN", "YELLOW", "PURPLE", "WHITE");
    public static final Set<String> STYLES = Set.of("SOLID", "SEGMENTED_6", "SEGMENTED_10", "SEGMENTED_12",
            "SEGMENTED_20");

    /**
     * One countdown's boss bar.
     *
     * @param color one of {@link #COLORS}
     * @param style one of {@link #STYLES}
     */
    public record Bar(boolean enabled, String color, String style) {
    }

    /** True when either display can show anything at all. */
    public boolean anyEnabled() {
        return actionBar || bossBar;
    }

    static DisplaySettings read(ConfigReader reader) {
        return new DisplaySettings(
                reader.integer("displays.update-ticks", 20, 5, 1200),
                reader.bool("displays.action-bar.enabled", false),
                reader.bool("displays.boss-bar.enabled", false),
                bar(reader, "spectator", "WHITE", "SOLID"),
                bar(reader, "combat", "RED", "SEGMENTED_10"),
                bar(reader, "grace", "GREEN", "SOLID"));
    }

    private static Bar bar(ConfigReader reader, String name, String color, String style) {
        String path = "displays.boss-bar." + name;
        String c = reader.string(path + ".color", color).trim().toUpperCase(Locale.ROOT);
        if (!COLORS.contains(c)) {
            reader.problem(path + ".color: '" + c + "' is not one of " + String.join(", ", COLORS.stream()
                    .sorted().toList()) + ", using " + color);
            c = color;
        }
        String s = reader.string(path + ".style", style).trim().toUpperCase(Locale.ROOT);
        // Adventure's names for the same styles.
        s = s.equals("PROGRESS") ? "SOLID" : s.startsWith("NOTCHED_") ? "SEGMENTED_" + s.substring(8) : s;
        if (!STYLES.contains(s)) {
            reader.problem(path + ".style: '" + s + "' is not one of " + String.join(", ", STYLES.stream()
                    .sorted().toList()) + ", using " + style);
            s = style;
        }
        return new Bar(reader.bool(path + ".enabled", true), c, s);
    }
}
