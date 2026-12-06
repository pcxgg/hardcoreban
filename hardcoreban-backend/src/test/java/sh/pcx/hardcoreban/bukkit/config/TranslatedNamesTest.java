package sh.pcx.hardcoreban.bukkit.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.Enforcement;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;

/** Ban sources, death causes and display states come from the message files. */
class TranslatedNamesTest extends PluginTestSupport {

    /** Lives and the action bar on, so /hcb display is available. */
    private static String withActionBar(String config) {
        return replaceOnce(replaceOnce(config, "lives:\n  enabled: false", "lives:\n  enabled: true"),
                "world (needs lives.enabled).\n    enabled: false", "world (needs lives.enabled).\n    enabled: true");
    }

    private static String replaceOnce(String text, String from, String to) {
        if (!text.contains(from)) {
            throw new IllegalStateException("config.yml no longer contains: " + from);
        }
        return text.replace(from, to);
    }

    private static Ban ban(BanSource source, BanMode mode) {
        return new Ban(UUID.randomUUID(), "Alice", 0, 1_000, source, mode, 1, null, null, null);
    }

    @Test
    void englishNames() {
        Enforcement enforcement = plugin.enforcement();
        assertEquals("death", enforcement.describe(ban(BanSource.DEATH, BanMode.BAN)));
        assertEquals("death, spectator", enforcement.describe(ban(BanSource.DEATH, BanMode.SPECTATOR)));
        assertEquals("combat log", enforcement.sourceName(BanSource.COMBAT_LOG));
        assertEquals("lava", enforcement.causeName("LAVA"));
        assertEquals("fall damage", enforcement.causeName("FALL"));
        assertEquals("leaving in combat", enforcement.causeName("COMBAT_LOG"));
        assertEquals("some new cause", enforcement.causeName("SOME_NEW_CAUSE"), "unknown causes keep their name");
        assertEquals("-", enforcement.causeName(null));
    }

    @Test
    void germanNames() throws Exception {
        restartWithConfig(config -> withActionBar(config.replace("language: \"en\"", "language: \"de\"")));
        awaitLoaded();
        Enforcement enforcement = plugin.enforcement();
        assertEquals("Tod, Zuschauer", enforcement.describe(ban(BanSource.DEATH, BanMode.SPECTATOR)));
        assertEquals("Admin", enforcement.describe(ban(BanSource.ADMIN, BanMode.BAN)));
        assertEquals("Lava", enforcement.causeName("LAVA"));
        assertEquals("Kampf verlassen", enforcement.causeName("COMBAT_LOG"));

        PlayerMock alice = join("Alice");
        lines(alice);
        alice.performCommand("hcb display actionbar off");
        List<String> reply = lines(alice);
        assertTrue(reply.contains("Deine Anzeige Aktionsleiste ist jetzt aus."), reply.toString());
    }

    @Test
    void theDisplayStateIsAMessage() throws Exception {
        restartWithConfig(TranslatedNamesTest::withActionBar);
        awaitLoaded();
        PlayerMock alice = join("Alice");
        lines(alice);
        alice.performCommand("hcb display actionbar on");
        List<String> reply = lines(alice);
        assertTrue(reply.contains("Your action bar is now on."), reply.toString());
    }
}
