package sh.pcx.hardcoreban.common.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import sh.pcx.hardcoreban.common.time.BanDuration;
import sh.pcx.hardcoreban.common.time.DurationParser;

/**
 * Typed, validating access to a {@link ConfigSource}. A bad value never throws: it is
 * replaced by the default and reported once through {@link #problems()}, so one typo cannot
 * take the plugin down (1.1.x called {@code Level.parse} on every log line and broke on a
 * misspelt {@code log-level}).
 */
public final class ConfigReader {

    private final ConfigSource source;
    private final List<String> problems = new ArrayList<>();

    public ConfigReader(ConfigSource source) {
        this.source = source;
    }

    /** Human-readable descriptions of every value that was rejected, in read order. */
    public List<String> problems() {
        return problems;
    }

    public void problem(String message) {
        problems.add(message);
    }

    public boolean has(String path) {
        return source.get(path) != null;
    }

    /**
     * The file's {@code config-version}: a number, or text that is one ({@code "3"}); null when
     * there is none or it is not a whole number.
     */
    public Integer configVersion() {
        Object value = source.get("config-version");
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** Whether {@code path} holds a section (an empty one included). */
    public boolean isSection(String path) {
        return source.get(path) instanceof Map<?, ?>;
    }

    public String string(String path, String def) {
        Object value = source.get(path);
        if (value == null) {
            return def;
        }
        if (value instanceof Map || value instanceof List) {
            problems.add(path + ": expected text, using '" + def + "'");
            return def;
        }
        return String.valueOf(value);
    }

    public boolean bool(String path, boolean def) {
        Object value = source.get(path);
        if (value == null) {
            return def;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if (text.equals("true") || text.equals("yes") || text.equals("on")) {
            return true;
        }
        if (text.equals("false") || text.equals("no") || text.equals("off")) {
            return false;
        }
        problems.add(path + ": '" + value + "' is not true or false, using " + def);
        return def;
    }

    public int integer(String path, int def, int min, int max) {
        Object value = source.get(path);
        if (value == null) {
            return def;
        }
        long number;
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            number = n.longValue();
        } else {
            try {
                number = Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException e) {
                problems.add(path + ": '" + value + "' is not a whole number, using " + def);
                return def;
            }
        }
        if (number < min || number > max) {
            problems.add(path + ": " + number + " is outside " + min + ".." + max + ", using " + def);
            return def;
        }
        return (int) number;
    }

    /** Accepts a list, or a single scalar as a one-element list. */
    public List<String> stringList(String path, List<String> def) {
        Object value = source.get(path);
        if (value == null) {
            return def;
        }
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object element : list) {
                if (element != null && !(element instanceof Map) && !(element instanceof List)) {
                    out.add(String.valueOf(element));
                }
            }
            return out;
        }
        if (value instanceof Map) {
            problems.add(path + ": expected a list, using " + def);
            return def;
        }
        return List.of(String.valueOf(value));
    }

    /** A flat section of scalars; non-scalar entries are reported and skipped. */
    public Map<String, String> stringMap(String path) {
        Object value = source.get(path);
        Map<String, String> out = new LinkedHashMap<>();
        if (value == null) {
            return out;
        }
        if (!(value instanceof Map<?, ?> map)) {
            problems.add(path + ": expected a section of key: value pairs, ignoring it");
            return out;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object v = entry.getValue();
            if (v == null || v instanceof Map || v instanceof List) {
                problems.add(path + "." + entry.getKey() + ": expected a single value, ignoring it");
                continue;
            }
            out.put(String.valueOf(entry.getKey()), String.valueOf(v));
        }
        return out;
    }

    /** Keys of a section, in file order; empty when absent. A non-section value is reported. */
    public List<String> keys(String path) {
        Object value = source.get(path);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            problems.add(path + ": expected a section, ignoring it");
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object key : map.keySet()) {
            out.add(String.valueOf(key));
        }
        return out;
    }

    /**
     * A length of time that may also be switched off: {@code 0}, {@code off}, {@code none} or
     * {@code false} read as 0; {@code permanent} as {@link Long#MAX_VALUE}.
     *
     * @return milliseconds, 0 when off
     */
    public long millisOrOff(String path, String def) {
        Object value = source.get(path);
        String text = value == null ? def : value instanceof Map || value instanceof List ? null
                : String.valueOf(value).trim();
        if (text != null && isOff(text)) {
            return 0;
        }
        try {
            if (text == null) {
                throw new IllegalArgumentException("expected text such as 10m or 0");
            }
            return DurationParser.parse(text).toMillis();
        } catch (IllegalArgumentException e) {
            problems.add(path + ": " + e.getMessage() + ", using " + def);
            return isOff(def) ? 0 : DurationParser.parse(def).toMillis();
        }
    }

    private static boolean isOff(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.equals("0") || lower.equals("off") || lower.equals("none") || lower.equals("false")
                || lower.equals("0s");
    }

    /** A list of durations; an entry that does not parse is reported and skipped. */
    public List<BanDuration> durationList(String path, List<BanDuration> def) {
        Object value = source.get(path);
        if (value == null) {
            return def;
        }
        List<BanDuration> out = new ArrayList<>();
        for (String entry : stringList(path, List.of())) {
            try {
                out.add(DurationParser.parse(entry));
            } catch (IllegalArgumentException e) {
                problems.add(path + ": " + e.getMessage() + ", skipping it");
            }
        }
        return out;
    }

    public BanDuration duration(String path, String def) {
        Object value = source.get(path);
        if (value == null) {
            return DurationParser.parse(def);
        }
        try {
            if (value instanceof Map || value instanceof List) {
                throw new IllegalArgumentException("expected text such as 24h");
            }
            return DurationParser.parse(String.valueOf(value));
        } catch (IllegalArgumentException e) {
            problems.add(path + ": " + e.getMessage() + ", using " + def);
            return DurationParser.parse(def);
        }
    }
}
