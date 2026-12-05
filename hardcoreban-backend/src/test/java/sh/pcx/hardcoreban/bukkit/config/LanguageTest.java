package sh.pcx.hardcoreban.bukkit.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sh.pcx.hardcoreban.common.config.PaperSettings;

/** The language setting and the bundled translations. */
class LanguageTest {

    private static final Pattern TAG = Pattern.compile("<([a-z_]+)>");

    @TempDir
    Path folder;

    private static YamlConfiguration yaml(String text) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    private static Set<String> tags(String template) {
        Set<String> out = new TreeSet<>();
        Matcher matcher = TAG.matcher(template);
        while (matcher.find()) {
            out.add(matcher.group(1));
        }
        return out;
    }

    /**
     * Every translation has every English key and nothing else, keeps each message's
     * placeholders and formatting tags, and says it was drafted by machine.
     */
    @ParameterizedTest
    @ValueSource(strings = {"de", "es", "fr", "it", "pl"})
    void translationsAreCompleteAndKeepTheirPlaceholders(String language) throws Exception {
        YamlConfiguration english = yaml(ConfigFilesTest.bundled("messages.yml"));
        String text = ConfigFilesTest.bundled("messages_" + language + ".yml");
        YamlConfiguration translation = yaml(text);

        assertTrue(text.contains("MACHINE-DRAFTED"), "marked as machine-drafted");
        assertEquals(english.getKeys(false), translation.getKeys(false));
        for (String key : english.getKeys(false)) {
            assertEquals(tags(english.getString(key)), tags(translation.getString(key)), language + ": " + key);
        }
    }

    @Test
    void everyListedLanguageHasAFile() throws IOException {
        for (String language : PaperSettings.LANGUAGES) {
            ConfigFilesTest.bundled(ConfigFiles.messagesFile(language));
        }
    }

    private ConfigFiles.Loaded load(String language) throws IOException {
        Files.createDirectories(folder);
        Path config = folder.resolve("config.yml");
        String template = ConfigFilesTest.bundled("config.yml");
        if (!Files.exists(config)) {
            Files.writeString(config, template.replace("language: \"en\"", "language: \"" + language + "\""),
                    StandardCharsets.UTF_8);
        }
        return ConfigFiles.load(folder, ConfigFilesTest::bundled);
    }

    @Test
    void aLanguageUsesItsOwnFileWithTheTranslationAndEnglishBehindIt() throws IOException {
        Path german = folder.resolve("messages_de.yml");
        Files.createDirectories(folder);
        // The admin's copy only overrides one message.
        Files.writeString(german, "list-empty: \"<yellow>Keiner.\"\n", StandardCharsets.UTF_8);

        ConfigFiles.Loaded loaded = load("de");

        assertEquals("de", loaded.settings().language());
        assertEquals("<yellow>Keiner.", loaded.messages().get("list-empty"));
        assertEquals("<red>Dazu hast du keine Berechtigung.", loaded.messages().get("no-permission"));
        assertFalse(Files.exists(folder.resolve("messages.yml")), "the English file is not needed");
    }

    @Test
    void theLanguageFileIsWrittenOnFirstUse() throws IOException {
        ConfigFiles.Loaded loaded = load("fr");
        assertTrue(Files.readString(folder.resolve("messages_fr.yml")).contains("MACHINE-DRAFTED"));
        assertEquals("<red>Tu n'as pas la permission de faire cela.", loaded.messages().get("no-permission"));
    }

    @Test
    void englishFillsKeysATranslationLacks() throws Exception {
        Messages messages = Messages.load(yaml(""), yaml("a: \"english a\"\nb: \"english b\""), yaml("a: \"deutsch a\""));
        assertEquals("deutsch a", messages.get("a"));
        assertEquals("english b", messages.get("b"));
    }

    @Test
    void anUnknownLanguageFallsBackToEnglish() throws IOException {
        ConfigFiles.Loaded loaded = load("tlh");
        assertEquals("en", loaded.settings().language());
        assertTrue(loaded.problems().stream().anyMatch(p -> p.startsWith("language: 'tlh'")), loaded.problems().toString());
        assertEquals("<red>You don't have permission to do that.", loaded.messages().get("no-permission"));
    }
}
