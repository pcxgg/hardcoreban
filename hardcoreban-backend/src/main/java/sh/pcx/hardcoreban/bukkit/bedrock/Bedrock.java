package sh.pcx.hardcoreban.bukkit.bedrock;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import sh.pcx.hardcoreban.common.service.PluginLog;

/**
 * Bedrock players joining through Geyser and Floodgate (a soft dependency). Floodgate gives them
 * a name with a prefix (by default {@code .}) and a UUID whose upper half is zero. Commands,
 * lookups and tab completion use this to find them by their name with or without the prefix.
 */
public interface Bedrock {

    /** No Floodgate on the server. */
    Bedrock NONE = new Bedrock() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public String prefix() {
            return "";
        }

        @Override
        public CompletableFuture<Optional<UUID>> uuidFor(String gamertag) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    };

    /** Whether Floodgate is installed and its API answered. */
    boolean available();

    /** The prefix Floodgate puts in front of Bedrock names; empty without Floodgate. */
    String prefix();

    /**
     * The Floodgate UUID of a Bedrock gamertag (asked from Geyser's global API by Floodgate;
     * never blocks the caller). Empty when unknown or without Floodgate.
     */
    CompletableFuture<Optional<UUID>> uuidFor(String gamertag);

    /**
     * Whether the UUID is a Floodgate (Bedrock) UUID, online or not. Floodgate builds them from
     * the Xbox user id, with the upper 64 bits zero.
     */
    default boolean isBedrock(UUID uuid) {
        return uuid != null && uuid.getMostSignificantBits() == 0 && uuid.getLeastSignificantBits() != 0;
    }

    /** {@code name} with the Bedrock prefix, if Floodgate has one and the name lacks it. */
    default String withPrefix(String name) {
        String prefix = prefix();
        return prefix.isEmpty() || name.startsWith(prefix) ? name : prefix + name;
    }

    /** {@code name} without the Bedrock prefix. */
    default String withoutPrefix(String name) {
        String prefix = prefix();
        return !prefix.isEmpty() && name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    }

    /**
     * Whether {@code name} starts with what was typed, ignoring case and, for Bedrock names,
     * the prefix: {@code ste} matches {@code .Steve}.
     */
    default boolean matches(String name, String typed) {
        String lowerName = name.toLowerCase(Locale.ROOT);
        String lowerTyped = typed.toLowerCase(Locale.ROOT);
        if (lowerName.startsWith(lowerTyped)) {
            return true;
        }
        String prefix = prefix();
        return !prefix.isEmpty() && name.startsWith(prefix)
                && lowerName.substring(prefix.length()).startsWith(lowerTyped);
    }

    /** Floodgate's API if the floodgate plugin is enabled, else {@link #NONE}. Main thread. */
    static Bedrock detect(PluginManager plugins, PluginLog log) {
        Plugin floodgate = plugins.getPlugin("floodgate");
        if (floodgate == null || !floodgate.isEnabled()) {
            return NONE;
        }
        try {
            Bedrock bedrock = FloodgateBedrock.load(floodgate.getClass().getClassLoader());
            log.info("Floodgate found: Bedrock players can be named with or without the prefix '"
                    + bedrock.prefix() + "'");
            return bedrock;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            log.warn("Floodgate is installed but its API could not be used (" + e
                    + "); Bedrock names are only matched exactly");
            return NONE;
        }
    }
}
