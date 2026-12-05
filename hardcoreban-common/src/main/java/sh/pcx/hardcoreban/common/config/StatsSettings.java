package sh.pcx.hardcoreban.common.config;

/**
 * The {@code stats} section.
 *
 * @param enabled whether {@code /hardcoreban stats} and {@code /hardcoreban top} are available
 *                (they still need their permissions). Deaths and survival times are recorded
 *                either way, so switching it on later shows the full history.
 */
public record StatsSettings(boolean enabled) {

    static StatsSettings read(ConfigReader reader) {
        return new StatsSettings(reader.bool("stats.enabled", true));
    }
}
