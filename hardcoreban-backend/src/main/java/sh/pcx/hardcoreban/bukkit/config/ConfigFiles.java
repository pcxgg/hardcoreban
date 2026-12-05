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
import sh.pcx.hardcoreban.common.config.ConfigUpgrade;
import sh.pcx.hardcoreban.common.config.LegacyConfig;
import sh.pcx.hardcoreban.common.config.PaperSettings;

/**
 * Reads {@code config.yml} and {@code messages.yml} from the data folder: writes the bundled
 * files on first start, upgrades a 1.1.x config in place (with a backup) and validates the
 * result once. Bad values never stop the plugin; they are replaced by defaults and reported.
 */
public final class ConfigFiles {

    public static final String CONFIG = "config.yml";
    public static final String MESSAGES = "messages.yml";
    /** The data folder 1.1.x used: its plugin was called HardcoreBan-Paper. */
    public static final String LEGACY_FOLDER = "HardcoreBan-Paper";

    /** Reads a bundled resource as text. */
    @FunctionalInterface
    public interface Resources {
        String read(String name) throws IOException;
    }

    /**
     * @param problems values that were rejected and replaced by defaults
     * @param notices  one-off information for the admin (migration steps)
     */
    public record Loaded(PaperSettings settings, Messages messages, List<String> problems,
                         List<String> notices) {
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

        ConfigReader reader = new ConfigReader(source);
        Object version = source.get("config-version");
        if (version instanceof Number number && number.intValue() > PaperSettings.CONFIG_VERSION) {
            reader.problem("config-version " + number + " was written by a newer HardcoreBan; settings this "
                    + "version does not know are ignored");
        }
        PaperSettings settings = PaperSettings.read(reader);

        // English is messages.yml; another language has its own file, messages_<language>.yml,
        // so switching languages never mixes an edited English file into a translation.
        String language = settings.language();
        List<YamlConfiguration> bundled = new ArrayList<>();
        bundled.add(parseBundled(MESSAGES, messagesTemplate));
        String languageFile = messagesFile(language);
        String languageTemplate = messagesTemplate;
        if (!language.equals("en")) {
            languageTemplate = resources.read(languageFile);
            bundled.add(parseBundled(languageFile, languageTemplate));
        }
        Path messagesPath = dataFolder.resolve(languageFile);
        if (!Files.exists(messagesPath)) {
            Files.writeString(messagesPath, languageTemplate, StandardCharsets.UTF_8);
        }
        return new Loaded(settings, Messages.load(parse(messagesPath), bundled.toArray(new YamlConfiguration[0])),
                List.copyOf(reader.problems()), List.copyOf(notices));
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
