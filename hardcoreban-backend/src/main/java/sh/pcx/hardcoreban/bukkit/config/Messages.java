package sh.pcx.hardcoreban.bukkit.config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/**
 * The MiniMessage templates from {@code messages.yml}, with the bundled file as fallback for
 * every key the admin's copy lacks.
 */
public final class Messages {

    /** 1.1.x wrote placeholders as {time}; 2.0 uses MiniMessage tags like <time>. */
    private static final Pattern LEGACY_PLACEHOLDER = Pattern.compile("\\{([a-z0-9_-]+)}");

    private final Map<String, String> templates;
    private final DurationFormatter.Units units;

    public Messages(Map<String, String> templates) {
        this.templates = Map.copyOf(templates);
        DurationFormatter.Units english = DurationFormatter.Units.ENGLISH;
        this.units = new DurationFormatter.Units(
                this.templates.getOrDefault("unit-day", english.day()),
                this.templates.getOrDefault("unit-hour", english.hour()),
                this.templates.getOrDefault("unit-minute", english.minute()),
                this.templates.getOrDefault("unit-second", english.second()),
                this.templates.getOrDefault("duration-permanent", english.permanent()));
    }

    /** The duration units of this language (unit-* and duration-permanent, plain text). */
    public DurationFormatter.Units units() {
        return units;
    }

    /** A span of time for players, in this language's units: "1d 2h". */
    public String duration(long millis) {
        return DurationFormatter.format(millis, units);
    }

    /**
     * @param defaults the bundled files, weakest first (English, then the configured language),
     *                 used for keys {@code file} does not have
     */
    public static Messages load(ConfigurationSection file, ConfigurationSection... defaults) {
        Map<String, String> out = new HashMap<>();
        List<ConfigurationSection> layers = new ArrayList<>(List.of(defaults));
        layers.add(file);
        for (ConfigurationSection section : layers) {
            for (String key : section.getKeys(false)) {
                Object value = section.get(key);
                if (value instanceof String text) {
                    out.put(key, modernize(text));
                }
            }
        }
        return new Messages(out);
    }

    /** Rewrites 1.1.x {@code {placeholder}} syntax to {@code <placeholder>}. */
    public static String modernize(String template) {
        Matcher matcher = LEGACY_PLACEHOLDER.matcher(template);
        return matcher.replaceAll("<$1>");
    }

    /** The template for {@code key}; a visible marker when even the bundled file lacks it. */
    public String get(String key) {
        String template = templates.get(key);
        return template != null ? template : "<red>[HardcoreBan] missing message '" + key + "'";
    }

    public boolean has(String key) {
        return templates.containsKey(key);
    }

    /** Builds a placeholder map from alternating names and values. */
    public static Map<String, String> placeholders(String... namesAndValues) {
        if (namesAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("placeholders come in name/value pairs");
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            out.put(namesAndValues[i], namesAndValues[i + 1] == null ? "" : namesAndValues[i + 1]);
        }
        return out;
    }
}
