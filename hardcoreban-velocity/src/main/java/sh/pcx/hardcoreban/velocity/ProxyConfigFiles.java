package sh.pcx.hardcoreban.velocity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import sh.pcx.hardcoreban.common.config.FailClosedSource;
import sh.pcx.hardcoreban.common.config.LegacyConfig;
import sh.pcx.hardcoreban.common.config.MapConfigSource;
import sh.pcx.hardcoreban.common.config.ProxySettings;

/**
 * Reads the proxy's {@code config.yml}: writes the bundled file on first start, upgrades a
 * 1.1.x file in place (with a backup), adds what a 2.0 file lacks (config-version 2 to 3:
 * {@code storage.mysql.ssl-verify}, with a backup) and validates the result once. Bad values never stop
 * the plugin: they are replaced by defaults and reported.
 *
 * <p>A config.yml that cannot be parsed must not switch enforcement off: every config that
 * loads is copied to {@value #LAST_GOOD}, and at startup ({@link #loadForStartup}) a broken
 * file is replaced by that copy or, without one, by the defaults with fail-closed on and no
 * database (connections to the default hardcore servers are then refused).
 */
public final class ProxyConfigFiles {

    public static final String CONFIG = "config.yml";
    /** Copy of the last config.yml that loaded, used at startup when config.yml is broken. */
    public static final String LAST_GOOD = "config.last-good.yml";

    /**
     * @param problems     values that were rejected and replaced by defaults
     * @param notices      one-off information for the admin (migration steps)
     * @param fallback     why config.yml itself was not used, null when it was
     * @param storageKnown false when the settings are only defaults standing in for an
     *                     unreadable config.yml: no database may be opened with them
     */
    public record Loaded(ProxySettings settings, List<String> problems, List<String> notices, String fallback,
                         boolean storageKnown) {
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

        List<String> warnings = new ArrayList<>();
        Integer fileVersion = new ConfigReader(source).configVersion();
        if (fileVersion != null && fileVersion == 2) {
            // 2 to 3 (2.1.2): storage.mysql.ssl-verify; ssl on keeps connecting unverified. A file
            // the key cannot be added to keeps config-version 2 when ssl is on, so it stays unverified
            // (StorageSettings) instead of being switched to the new default.
            boolean ssl = ConfigUpgrade.sslOn(source);
            ConfigUpgrade.SslVerifyUpgrade added = ConfigUpgrade.addSslVerify(
                    Files.readString(config, StandardCharsets.UTF_8), template, ssl, "this proxy");
            String upgraded = ConfigUpgrade.setVersion(added.text(), ProxySettings.CONFIG_VERSION);
            if (added.placed() ? keepsSsl(upgraded, ssl) : !ssl) {
                Path backup = ConfigUpgrade.backup(config, "v2");
                Path temp = config.resolveSibling(CONFIG + ".tmp");
                Files.writeString(temp, upgraded, StandardCharsets.UTF_8);
                Files.move(temp, config, StandardCopyOption.REPLACE_EXISTING);
                notices.add("Updated config.yml to config-version " + ProxySettings.CONFIG_VERSION + ": added "
                        + "storage.mysql.ssl-verify (check the database server's certificate when ssl is on); the old "
                        + "file was saved as " + backup.getFileName());
                if (added.warning() != null) {
                    warnings.add(added.warning());
                }
                source = parse(config);
            }
        }

        ConfigReader reader = new ConfigReader(source);
        Object version = source.get("config-version");
        if (version instanceof Number number && number.intValue() > ProxySettings.CONFIG_VERSION) {
            reader.problem("config-version " + number + " was written by a newer HardcoreBan; settings this "
                    + "version does not know are ignored");
        }
        ProxySettings settings = ProxySettings.read(reader);
        try {
            Files.copy(config, dataFolder.resolve(LAST_GOOD), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            notices.add("Could not save " + LAST_GOOD + " (the fallback for a broken config.yml): " + e.getMessage());
        }
        warnings.addAll(reader.problems());
        return new Loaded(settings, List.copyOf(warnings), List.copyOf(notices), null, true);
    }

    /**
     * {@link #load}, except that a config.yml that cannot be read is replaced (see the class
     * comment) instead of failing. {@link Loaded#fallback()} says when that happened.
     *
     * @throws IOException only when the bundled template cannot be parsed
     */
    public static Loaded loadForStartup(Path dataFolder, String template) throws IOException {
        try {
            return load(dataFolder, template);
        } catch (IOException e) {
            List<String> problems = new ArrayList<>();
            Path lastGood = dataFolder.resolve(LAST_GOOD);
            if (Files.isRegularFile(lastGood)) {
                try {
                    ConfigReader reader = new ConfigReader(parse(lastGood));
                    ProxySettings settings = ProxySettings.read(reader);
                    return new Loaded(settings, List.copyOf(reader.problems()), List.of(), "config.yml cannot be used (" + e.getMessage()
                            + "). HardcoreBan keeps enforcing with the last configuration that loaded ("
                            + LAST_GOOD + ") until config.yml is fixed; then run /vhardcoreban reload.", true);
                } catch (IOException unreadable) {
                    problems.add(LAST_GOOD + " cannot be read either: " + unreadable.getMessage());
                }
            }
            ConfigSource defaults = new FailClosedSource(parseText(template, "the bundled " + CONFIG));
            ProxySettings settings = ProxySettings.read(new ConfigReader(defaults));
            return new Loaded(settings, List.copyOf(problems), List.of(), "config.yml cannot be used ("
                    + e.getMessage() + ") and there is no earlier configuration to fall back on. HardcoreBan runs on "
                    + "the defaults with fail-closed ON and without a database: connections to "
                    + String.join(", ", settings.hardcoreServers()) + " are REFUSED and other hardcore servers "
                    + "are only protected by their own HardcoreBan until config.yml is fixed and the proxy "
                    + "restarted.", false);
        }
    }

    /** Whether the upgraded text reads back with ssl as it was and, with ssl on, not verified. */
    private static boolean keepsSsl(String upgraded, boolean ssl) {
        try {
            return ConfigUpgrade.keepsSsl(parseText(upgraded, CONFIG), ssl);
        } catch (IOException e) {
            return false;
        }
    }

    static ConfigSource parse(Path file) throws IOException {
        return parseText(Files.readString(file, StandardCharsets.UTF_8), file.getFileName().toString());
    }

    private static ConfigSource parseText(String text, String name) throws IOException {
        Object root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        } catch (YAMLException e) {
            throw new IOException(name + " is not valid YAML: " + firstLine(e.getMessage()), e);
        }
        if (root != null && !(root instanceof Map<?, ?>)) {
            throw new IOException(name + " is not valid YAML: the top level must be a section");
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
