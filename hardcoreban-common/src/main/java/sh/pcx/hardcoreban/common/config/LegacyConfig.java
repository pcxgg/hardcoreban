package sh.pcx.hardcoreban.common.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import sh.pcx.hardcoreban.common.time.DurationParser;

/**
 * Maps a 1.1.x {@code config.yml} (which has no {@code config-version}) onto the 2.0 layout.
 * Pure functions: the platform code does the file handling (backup, rewrite).
 */
public final class LegacyConfig {

    private static final Set<String> DEBUG_LEVELS = Set.of("CONFIG", "FINE", "FINER", "FINEST", "ALL");
    private static final String[] PAPER_MESSAGE_KEYS =
            {"death-ban", "kick-message", "join-banned", "gamemode-reset"};
    private static final String[] PROXY_MESSAGE_KEYS = {"title-banned", "subtitle-banned", "chat-banned"};

    private LegacyConfig() {
    }

    /** True for a file written by 1.1.x or older (either platform). */
    public static boolean isLegacy(ConfigSource old) {
        if (old.get("config-version") != null) {
            return false;
        }
        return old.get("hardcore-world") != null
                || old.get("hardcore-server") != null
                || old.get("database") != null
                || old.get("ban-duration.unit") != null
                || old.get("ban-duration.amount") != null
                || old.get("set-spectator-on-death") != null;
    }

    /**
     * @param notes receives one line per decision worth telling the admin about
     * @return 2.0 Paper config values keyed by dotted path; keys absent from the old file are
     *         left out so the 2.0 defaults apply
     */
    public static Map<String, Object> migratePaper(ConfigSource old, List<String> notes) {
        ConfigReader reader = new ConfigReader(old);
        Map<String, Object> out = new LinkedHashMap<>();

        if (reader.has("ban-duration.amount") || reader.has("ban-duration.unit")) {
            String unit = reader.string("ban-duration.unit", "hours");
            Object amount = old.get("ban-duration.amount");
            try {
                long value = amount == null ? 24 : Long.parseLong(String.valueOf(amount).trim());
                out.put("ban-duration", DurationParser.fromLegacy(unit, value).toString());
            } catch (IllegalArgumentException e) {
                notes.add("ban-duration: could not read the old unit/amount (" + e.getMessage()
                        + "); using the default of 24h");
            }
        }

        if (reader.has("affect-all-worlds")) {
            out.put("worlds.affect-all-worlds", reader.bool("affect-all-worlds", false));
        }
        if (reader.has("hardcore-world")) {
            out.put("worlds.hardcore-worlds", List.of(reader.string("hardcore-world", "world")));
        }
        notes.add("worlds.include-dimensions is new and defaults to true: deaths in the Nether and End "
                + "of a hardcore world are now banned too (1.1.x ignored them). Set it to false to keep "
                + "the old behaviour");

        if (reader.has("reset-gamemode")) {
            out.put("reset-gamemode", reader.string("reset-gamemode", "SURVIVAL"));
        }
        if (reader.has("set-spectator-on-death")) {
            out.put("death.set-spectator", reader.bool("set-spectator-on-death", true));
        }
        if (reader.has("kick-delay-ticks")) {
            out.put("death.kick-delay-ticks", reader.integer("kick-delay-ticks", 60, 1, 72_000));
        }

        // 1.1.x only knew MySQL, so an existing install keeps using it (and its data).
        out.put("storage.type", "mysql");
        copyDatabase(reader, out);
        notes.add("storage.type was set to mysql because 1.1.x only supported MySQL/MariaDB; existing "
                + "bans are imported from the hardcoreban_bans table on first connect");

        String level = reader.string("log-level", "INFO").trim().toUpperCase(Locale.ROOT);
        if (DEBUG_LEVELS.contains(level)) {
            out.put("debug", true);
        }
        if (reader.has("check-interval")) {
            notes.add("check-interval was removed: expiry is now tracked in memory");
        }
        return out;
    }

    /** The 1.1.x Paper messages, keyed as in the new {@code messages.yml}. */
    public static Map<String, String> paperMessages(ConfigSource old) {
        return messages(old, PAPER_MESSAGE_KEYS);
    }

    public static Map<String, Object> migrateProxy(ConfigSource old, List<String> notes) {
        ConfigReader reader = new ConfigReader(old);
        Map<String, Object> out = new LinkedHashMap<>();
        if (reader.has("hardcore-server")) {
            out.put("hardcore-servers", List.of(reader.string("hardcore-server", "world")));
        }
        out.put("storage.type", "mysql");
        copyDatabase(reader, out);
        if (reader.has("check-interval")) {
            out.put("storage.refresh-interval-seconds", reader.integer("check-interval", 10, 1, 3600));
        }
        for (Map.Entry<String, String> message : messages(old, PROXY_MESSAGE_KEYS).entrySet()) {
            out.put("messages." + message.getKey(), message.getValue());
        }
        notes.add("hardcore-server became the list hardcore-servers; storage.type was set to mysql");
        return out;
    }

    private static void copyDatabase(ConfigReader reader, Map<String, Object> out) {
        if (reader.has("database.host")) {
            out.put("storage.mysql.host", reader.string("database.host", "localhost"));
        }
        if (reader.has("database.port")) {
            out.put("storage.mysql.port", reader.integer("database.port", 3306, 1, 65535));
        }
        if (reader.has("database.database")) {
            out.put("storage.mysql.database", reader.string("database.database", "minecraft"));
        }
        if (reader.has("database.username")) {
            out.put("storage.mysql.username", reader.string("database.username", "root"));
        }
        if (reader.has("database.password")) {
            out.put("storage.mysql.password", reader.string("database.password", ""));
        }
        // 1.1.x hard-coded useSSL=false; keep the connection working exactly as before.
        out.put("storage.mysql.ssl", false);
    }

    private static Map<String, String> messages(ConfigSource old, String[] keys) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) {
            Object value = old.get("messages." + key);
            if (value instanceof String text && !text.isBlank()) {
                out.put(key, text);
            }
        }
        return out;
    }
}
