package sh.pcx.hardcoreban.common.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.config.CommandHookSettings;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.MapConfigSource;
import sh.pcx.hardcoreban.common.config.PaperSettings;

class CommandTemplatesTest {

    @Test
    void ordinaryValuesPassUnchanged() {
        assertEquals("lp user .Bedrock_Guy parent add dead",
                CommandTemplates.fill("/lp user {player} parent add dead", Map.of("player", ".Bedrock_Guy")));
        assertEquals("note 0b3f5a1e-0000-4000-8000-000000000001 1d 2h",
                CommandTemplates.fill("note {uuid} {time}",
                        Map.of("uuid", "0b3f5a1e-0000-4000-8000-000000000001", "time", "1d 2h")));
        assertEquals("say Grüße, Spieler!", CommandTemplates.fill("say {reason}", Map.of("reason", "Grüße, Spieler!")));
    }

    @Test
    void valuesCannotInjectCommandsSelectorsOrFormatting() {
        String filled = CommandTemplates.fill("kick {player} {reason}", Map.of(
                "player", "Steve",
                "reason", "x\nop Steve; /stop && @a[r=1] §c{player} \"q\" `b` $(x) <red>"));
        assertEquals("kick Steve x op Steve stop ar1 cplayer q b x red", filled);
        assertTrue(!filled.contains("\n") && !filled.contains("@") && !filled.contains("/"));
    }

    @Test
    void unknownPlaceholdersStayAndLongValuesAreCut() {
        assertEquals("say {nope}", CommandTemplates.fill("say {nope}", Map.of()));
        String long200 = "a".repeat(200);
        assertEquals(CommandTemplates.MAX_VALUE_LENGTH,
                CommandTemplates.fill("{v}", Map.of("v", long200)).length());
        assertNull(CommandTemplates.fill(" / ", Map.of()));
        assertEquals("", CommandTemplates.sanitize("  ;;  "));
    }

    @Test
    void settingsReadTheListsAndRefuseAnEmptyReplacement() {
        ConfigReader reader = new ConfigReader(new MapConfigSource(Map.of("command-hooks", Map.of(
                "on-ban", List.of("say {player}", " "),
                "replace-ban", Map.of("enabled", true)))));
        CommandHookSettings hooks = PaperSettings.read(reader).commandHooks();
        assertEquals(List.of("say {player}"), hooks.onBan());
        assertEquals(List.of(), hooks.onReturn());
        assertTrue(!hooks.replaceBan());
        assertEquals(1, reader.problems().size());
    }
}
