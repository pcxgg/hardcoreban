package sh.pcx.hardcoreban.bukkit.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class MessagesTest {

    @Test
    void legacyBracePlaceholdersBecomeTags() {
        assertEquals("<red>Banned for <time>.", Messages.modernize("<red>Banned for {time}."));
        assertEquals("{Time} {not a tag}", Messages.modernize("{Time} {not a tag}"));
    }

    @Test
    void missingKeysFallBackToTheBundledFile() throws Exception {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.loadFromString("a: \"default a\"\nb: \"default b\"\n");
        YamlConfiguration file = new YamlConfiguration();
        file.loadFromString("a: \"custom {time}\"\n");

        Messages messages = Messages.load(file, defaults);

        assertEquals("custom <time>", messages.get("a"));
        assertEquals("default b", messages.get("b"));
        assertTrue(messages.get("c").contains("missing message 'c'"));
    }

    @Test
    void placeholdersComeInPairs() {
        assertEquals("1", Messages.placeholders("a", "1", "b", null).get("a"));
        assertEquals("", Messages.placeholders("a", "1", "b", null).get("b"));
        assertThrows(IllegalArgumentException.class, () -> Messages.placeholders("a"));
    }
}
