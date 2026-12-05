package sh.pcx.hardcoreban.common.config;

/**
 * Minimal read access to a parsed configuration file, so the settings model can be shared
 * by Paper (Bukkit YAML) and Velocity (SnakeYAML) and tested without either.
 */
@FunctionalInterface
public interface ConfigSource {

    /**
     * @param path dot-separated key, e.g. {@code storage.mysql.host}
     * @return null when absent; otherwise a String, Number, Boolean, {@code List<?>} or
     *         {@code Map<String, ?>} (for a section)
     */
    Object get(String path);
}
