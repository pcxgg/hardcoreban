package sh.pcx.hardcoreban.bukkit.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.ConfigSource;
import sh.pcx.hardcoreban.common.config.ConfigUpgrade;
import sh.pcx.hardcoreban.common.config.FailClosedSource;
import sh.pcx.hardcoreban.common.config.LegacyConfig;
import sh.pcx.hardcoreban.common.config.PaperSettings;

/**
 * Reads {@code config.yml} and {@code messages.yml} from the data folder: writes the bundled
 * files on first start, upgrades a 1.1.x config in place (with a backup), adds the sections
 * a 2.0 config lacks (config-version 2 to 3: {@code service}; 3 to 4:
 * {@code storage.mysql.ssl-verify}; each with a backup) and validates the result once. Bad
 * values never stop the plugin: they are replaced by defaults and reported.
 *
 * <p>A config.yml that cannot be parsed at all must not switch enforcement off. Every config
 * that loads is copied to {@value #LAST_GOOD}; at startup ({@link #loadForStartup}) a broken
 * config.yml is replaced by that copy, or, without one, by the defaults with fail-closed on
 * and no database (so every login is refused until the file is fixed). A broken messages
 * file only costs its customisations: the bundled messages are used.
 */
public final class ConfigFiles {

    public static final String CONFIG = "config.yml";
    public static final String MESSAGES = "messages.yml";
    /** Copy of the last config.yml that loaded, used at startup when config.yml is broken. */
    public static final String LAST_GOOD = "config.last-good.yml";
    /** The data folder 1.1.x used: its plugin was called HardcoreBan-Paper. */
    public static final String LEGACY_FOLDER = "HardcoreBan-Paper";

    /** Reads a bundled resource as text. */
    @FunctionalInterface
    public interface Resources {
        String read(String name) throws IOException;
    }

    /**
     * @param problems     values that were rejected and replaced by defaults
     * @param notices      one-off information for the admin (migration steps)
     * @param fallback     why config.yml itself was not used, null when it was
     * @param storageKnown false when the storage settings are only defaults standing in for an
     *                     unreadable config.yml: no database may be opened with them
     */
    public record Loaded(PaperSettings settings, Messages messages, List<String> problems,
                         List<String> notices, String fallback, boolean storageKnown) {
    }

    private ConfigFiles() {
    }

    /**
     * @throws IOException when a file cannot be read or written, or is not valid YAML; the
     *                     message says which file and why
     */
    public static Loaded load(Path dataFolder, Resources resources) throws IOException {
        Files.createDirectories(dataFolder);
        List<String> notices = new ArrayList<>();
        String configTemplate = resources.read(CONFIG);
        String messagesTemplate = resources.read(MESSAGES);

        Path config = dataFolder.resolve(CONFIG);
        if (!Files.exists(config)) {
            Path legacy = dataFolder.resolveSibling(LEGACY_FOLDER).resolve(CONFIG);
            if (Files.isRegularFile(legacy)) {
                Files.copy(legacy, config, StandardCopyOption.COPY_ATTRIBUTES);
                notices.add("Copied config.yml from the 1.1.x folder plugins/" + LEGACY_FOLDER
                        + " (that folder was left as it was and can be deleted)");
            } else {
                Files.writeString(config, configTemplate, StandardCharsets.UTF_8);
            }
        }

        YamlConfiguration yaml = parse(config);
        BukkitConfigSource source = new BukkitConfigSource(yaml);
        Path messages = dataFolder.resolve(MESSAGES);
        if (LegacyConfig.isLegacy(source)) {
            List<String> notes = new ArrayList<>();
            Map<String, Object> values = LegacyConfig.migratePaper(source, notes);
            ConfigUpgrade.Result result = ConfigUpgrade.upgrade(config, configTemplate, values, "1.1.x");
            notices.add("Upgraded config.yml from 1.1.x to the 2.0 layout; the old file was saved as "
                    + result.backup().getFileName());
            notices.addAll(notes);
            for (String path : result.unplaced()) {
                notices.add("Could not carry over the old setting for " + path);
            }
            if (!Files.exists(messages)) {
                Map<String, Object> oldMessages = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : LegacyConfig.paperMessages(source).entrySet()) {
                    oldMessages.put(entry.getKey(), Messages.modernize(entry.getValue()));
                }
                List<String> unplaced = new ArrayList<>();
                Files.writeString(messages, ConfigUpgrade.fill(messagesTemplate, oldMessages, unplaced),
                        StandardCharsets.UTF_8);
                if (!oldMessages.isEmpty()) {
                    notices.add("Moved the 1.1.x messages into messages.yml");
                }
            }
            yaml = parse(config);
            source = new BukkitConfigSource(yaml);
        }

        Integer startVersion = new ConfigReader(source).configVersion();
        if (startVersion != null && startVersion == 2) {
            String upgraded = ConfigUpgrade.setVersion(ConfigUpgrade.addSection(
                    Files.readString(config, StandardCharsets.UTF_8), configTemplate, "service"), 3);
            Path backup = ConfigUpgrade.backup(config, "v2");
            Path temp = config.resolveSibling(CONFIG + ".tmp");
            Files.writeString(temp, upgraded, StandardCharsets.UTF_8);
            Files.move(temp, config, StandardCopyOption.REPLACE_EXISTING);
            notices.add("Updated config.yml to config-version 3: added the "
                    + "service section (update notices, announcements and compatibility warnings from the PCX "
                    + "service); the old file was saved as " + backup.getFileName());
            yaml = parse(config);
            source = new BukkitConfigSource(yaml);
        }

        List<String> warnings = new ArrayList<>();
        Integer fileVersion = new ConfigReader(source).configVersion();
        if (fileVersion != null && fileVersion == 3) {
            // 3 to 4 (2.1.2): storage.mysql.ssl-verify; ssl on keeps connecting unverified. A file
            // the key cannot be added to keeps config-version 3 when ssl is on, so it stays unverified
            // (StorageSettings) instead of being switched to the new default.
            boolean ssl = ConfigUpgrade.sslOn(source);
            ConfigUpgrade.SslVerifyUpgrade added = ConfigUpgrade.addSslVerify(
                    Files.readString(config, StandardCharsets.UTF_8), configTemplate, ssl, "this server");
            String upgraded = ConfigUpgrade.setVersion(added.text(), PaperSettings.CONFIG_VERSION);
            if (added.placed() ? keepsSsl(upgraded, ssl) : !ssl) {
                Path backup = ConfigUpgrade.backup(config, "v3");
                Path temp = config.resolveSibling(CONFIG + ".tmp");
                Files.writeString(temp, upgraded, StandardCharsets.UTF_8);
                Files.move(temp, config, StandardCopyOption.REPLACE_EXISTING);
                notices.add("Updated config.yml to config-version " + PaperSettings.CONFIG_VERSION + ": added "
                        + "storage.mysql.ssl-verify (check the database server's certificate when ssl is on); the old "
                        + "file was saved as " + backup.getFileName());
                if (added.warning() != null) {
                    warnings.add(added.warning());
                }
                yaml = parse(config);
                source = new BukkitConfigSource(yaml);
            }
        }

        ConfigReader reader = new ConfigReader(source);
        Object version = source.get("config-version");
        if (version instanceof Number number && number.intValue() > PaperSettings.CONFIG_VERSION) {
            reader.problem("config-version " + number + " was written by a newer HardcoreBan; settings this "
                    + "version does not know are ignored");
        }
        PaperSettings settings = PaperSettings.read(reader);
        saveLastGood(config, dataFolder.resolve(LAST_GOOD), notices);

        List<String> problems = new ArrayList<>(warnings);
        problems.addAll(reader.problems());
        settings = settings.withLanguage(availableLanguage(dataFolder, settings.language(), problems));
        Messages loadedMessages = loadMessages(dataFolder, resources, messagesTemplate, settings.language(), problems);
        return new Loaded(settings, loadedMessages, List.copyOf(problems), List.copyOf(notices), null, true);
    }

    /**
     * {@link #load}, except that a config.yml that cannot be read is replaced (see the class
     * comment) instead of failing. {@link Loaded#fallback()} says when that happened.
     *
     * @throws IOException only when the plugin jar's own files cannot be read
     */
    public static Loaded loadForStartup(Path dataFolder, Resources resources) throws IOException {
        try {
            return load(dataFolder, resources);
        } catch (IOException e) {
            String error = e.getMessage();
            String configTemplate = resources.read(CONFIG);
            String messagesTemplate = resources.read(MESSAGES);
            List<String> problems = new ArrayList<>();
            PaperSettings settings;
            String fallback;
            boolean storageKnown;
            Path lastGood = dataFolder.resolve(LAST_GOOD);
            YamlConfiguration previous = null;
            if (Files.isRegularFile(lastGood)) {
                try {
                    previous = parse(lastGood);
                } catch (IOException unreadable) {
                    problems.add(LAST_GOOD + " cannot be read either: " + unreadable.getMessage());
                }
            }
            if (previous != null) {
                ConfigReader reader = new ConfigReader(new BukkitConfigSource(previous));
                settings = PaperSettings.read(reader);
                problems.addAll(reader.problems());
                storageKnown = true;
                fallback = "config.yml cannot be used (" + error + "). HardcoreBan keeps enforcing with the "
                        + "last configuration that loaded (" + LAST_GOOD + ") until config.yml is fixed; "
                        + "then run /hardcoreban reload.";
            } else {
                ConfigSource defaults = new FailClosedSource(
                        new BukkitConfigSource(parseBundled(CONFIG, configTemplate)));
                settings = PaperSettings.read(new ConfigReader(defaults));
                storageKnown = false;
                fallback = "config.yml cannot be used (" + error + ") and there is no earlier configuration to "
                        + "fall back on. HardcoreBan runs on the defaults with fail-closed ON and without a "
                        + "database: EVERY LOGIN IS REFUSED until config.yml is "
                        + "fixed and the server restarted.";
            }
            settings = settings.withLanguage(availableLanguage(dataFolder, settings.language(), problems));
            Messages messages = loadMessages(dataFolder, resources, messagesTemplate, settings.language(), problems);
            return new Loaded(settings, messages, List.copyOf(problems), List.of(), fallback, storageKnown);
        }
    }

    /** Whether the upgraded text reads back with ssl as it was and, with ssl on, not verified. */
    private static boolean keepsSsl(String upgraded, boolean ssl) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(upgraded);
        } catch (InvalidConfigurationException e) {
            return false;
        }
        return ConfigUpgrade.keepsSsl(new BukkitConfigSource(yaml), ssl);
    }

    private static void saveLastGood(Path config, Path lastGood, List<String> notices) {
        try {
            Files.copy(config, lastGood, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            notices.add("Could not save " + LAST_GOOD + " (the fallback for a broken config.yml): " + e.getMessage());
        }
    }

    /**
     * {@code language} when the plugin has its messages: bundled, or a file in the data folder
     * (downloaded with {@code /hardcoreban language download}). Otherwise English, with a problem.
     */
    static String availableLanguage(Path dataFolder, String language, List<String> problems) {
        if (PaperSettings.LANGUAGES.contains(language)
                || Files.isRegularFile(dataFolder.resolve(messagesFile(language)))) {
            return language;
        }
        problems.add("language: '" + language + "' is not bundled and " + messagesFile(language)
                + " does not exist (get it with /hardcoreban language download " + language + "), using en");
        return "en";
    }

    /**
     * The messages for {@code language}. A messages file that is not valid YAML is reported in
     * {@code problems} and the bundled messages are used instead. A language that is not bundled
     * has only its file in the data folder, over English.
     */
    private static Messages loadMessages(Path dataFolder, Resources resources, String messagesTemplate,
                                         String language, List<String> problems) throws IOException {
        // English is messages.yml; another language has its own file, messages_<language>.yml,
        // so switching languages never mixes an edited English file into a translation.
        List<YamlConfiguration> bundled = new ArrayList<>();
        bundled.add(parseBundled(MESSAGES, messagesTemplate));
        String languageFile = messagesFile(language);
        String languageTemplate = messagesTemplate;
        if (!language.equals("en") && PaperSettings.LANGUAGES.contains(language)) {
            languageTemplate = resources.read(languageFile);
            bundled.add(parseBundled(languageFile, languageTemplate));
        }
        Path messagesPath = dataFolder.resolve(languageFile);
        if (!Files.exists(messagesPath)) {
            Files.writeString(messagesPath, languageTemplate, StandardCharsets.UTF_8);
        }
        YamlConfiguration custom;
        try {
            custom = parse(messagesPath);
        } catch (IOException e) {
            problems.add(e.getMessage() + "; using the bundled messages until it is fixed");
            custom = new YamlConfiguration();
        }
        return Messages.load(custom, bundled.toArray(new YamlConfiguration[0]));
    }

    /** {@code messages.yml} for English, {@code messages_<language>.yml} otherwise. */
    public static String messagesFile(String language) {
        return language.equals("en") ? MESSAGES : "messages_" + language + ".yml";
    }

    private static YamlConfiguration parseBundled(String name, String text) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text);
        } catch (InvalidConfigurationException e) {
            throw new IOException("The bundled " + name + " is broken: " + e.getMessage(), e);
        }
        return yaml;
    }

    private static YamlConfiguration parse(Path file) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException e) {
            throw new IOException(file.getFileName() + " is not valid YAML: " + firstLine(e.getMessage()), e);
        }
        return yaml;
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "unknown error";
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}
