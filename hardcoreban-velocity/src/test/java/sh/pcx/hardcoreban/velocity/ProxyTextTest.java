package sh.pcx.hardcoreban.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.model.Ban;

class ProxyTextTest {

    private static String plain(String template, Map<String, String> placeholders) {
        return PlainTextComponentSerializer.plainText().serialize(ProxyText.render(template, placeholders));
    }

    @Test
    void fillsPlaceholdersInBothSyntaxes() {
        assertEquals("Ban expires in 1d 2h", plain("<yellow>Ban expires in <time>", Map.of("time", "1d 2h")));
        assertEquals("Wait 5m.", plain("<red>Wait {time}.", Map.of("time", "5m")));
    }

    @Test
    void placeholderValuesAreNeverParsedAsTags() {
        assertEquals("<red>Evil</red>", plain("<player>", Map.of("player", "<red>Evil</red>")));
    }

    @Test
    void formatsTimeLeft() {
        assertEquals("permanent", ProxyText.timeLeft(Ban.PERMANENT));
        assertEquals("1d 1h", ProxyText.timeLeft(25 * 3_600_000L));
    }
}
