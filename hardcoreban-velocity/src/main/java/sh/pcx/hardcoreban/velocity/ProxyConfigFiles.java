package sh.pcx.hardcoreban.velocity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.ConfigSource;
import sh.pcx.hardcoreban.common.config.ConfigUpgrade;
import sh.pcx.hardcoreban.common.config.LegacyConfig;
import sh.pcx.hardcoreban.common.config.MapConfigSource;
import sh.pcx.hardcoreban.common.config.ProxySettings;

/**
 * Reads the proxy's {@code config.yml}: writes the bundled file on first start, upgrades a
 * 1.1.x file in place (with a backup) and validates the result once. Bad values never stop
 * the plugin; they are replaced by defaults and reported.
 */
public final class ProxyConfigFiles {

    public static final String CONFIG = "config.yml";

    /**
     * @param problems values that were rejected and replaced by defaults
     * @param notices  one-off information for the admin (migration steps)
     */
    public record Loaded(ProxySettings settings, List<String> problems, List<String> notices) {
    }

    private ProxyConfigFiles() {
    }

    /**
     * @param template the bundled config.yml
     * @throws IOException when the file cannot be read or written, or is not valid YAML
     */
    public static Loaded load(Path dataFolder, String template) throws IOException {
        Files.createDirectories(dataFolder);
        List<String> notices = new ArrayList<>();
        Path config = dataFolder.resolve(CONFIG);
        if (!Files.exists(config)) {
            Files.writeString(config, template, StandardCharsets.UTF_8);
        }

        ConfigSource source = parse(config);
        if (LegacyConfig.isLegacy(source)) {
            List<String> notes = new ArrayList<>();
            Map<String, Object> values = LegacyConfig.migrateProxy(source, notes);
            ConfigUpgrade.Result result = ConfigUpgrade.upgrade(config, template, values, "1.1.x");
            notices.add("Upgraded config.yml from 1.1.x to the 2.0 layout; the old file was saved as "
                    + result.backup().getFileName());
            notices.addAll(notes);
            for (String path : result.unplaced()) {
                notices.add("Could not carry over the old setting for " + path);
            }
            source = parse(config);
        }

        ConfigReader reader = new ConfigReader(source);
        Object version = source.get("config-version");
        if (version instanceof Number number && number.intValue() > ProxySettings.CONFIG_VERSION) {
            reader.problem("config-version " + number + " was written by a newer HardcoreBan; settings this "
                    + "version does not know are ignored");
        }
        ProxySettings settings = ProxySettings.read(reader);
        return new Loaded(settings, List.copyOf(reader.problems()), List.copyOf(notices));
    }

    static ConfigSource parse(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Object root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        } catch (YAMLException e) {
            throw new IOException(file.getFileName() + " is not valid YAML: " + firstLine(e.getMessage()), e);
        }
        if (root != null && !(root instanceof Map<?, ?>)) {
            throw new IOException(file.getFileName() + " is not valid YAML: the top level must be a section");
        }
        return new MapConfigSource((Map<?, ?>) root);
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "unknown error";
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}
