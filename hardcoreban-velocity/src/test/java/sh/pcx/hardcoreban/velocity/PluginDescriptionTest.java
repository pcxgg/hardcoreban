package sh.pcx.hardcoreban.velocity;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** The velocity-plugin.json that Velocity's annotation processor writes from {@code @Plugin}. */
class PluginDescriptionTest {

    @Test
    void linksToTheLowerCaseRepository() throws IOException {
        try (InputStream in = HardcoreBanVelocity.class.getClassLoader().getResourceAsStream("velocity-plugin.json")) {
            assertNotNull(in, "velocity-plugin.json");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(json.contains("\"url\":\"https://github.com/pcxgg/hardcoreban\""), json);
        }
    }
}
