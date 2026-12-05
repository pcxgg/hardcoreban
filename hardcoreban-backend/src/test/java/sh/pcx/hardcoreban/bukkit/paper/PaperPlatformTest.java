package sh.pcx.hardcoreban.bukkit.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.Map;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.platform.Platform;
import sh.pcx.hardcoreban.bukkit.platform.PlatformType;

/** Paper platform pieces other than the scheduler contract (see PaperSchedulerContractTest). */
class PaperPlatformTest {

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    @Test
    void platformFactoryBuildsThePaperPlatform() {
        MockBukkit.mock();
        Plugin plugin = MockBukkit.createMockPlugin();
        Platform platform = Platform.create(plugin, PlatformType.FOLIA);
        assertEquals(PlatformType.FOLIA, platform.type());
        assertInstanceOf(PaperScheduler.class, platform.scheduler());
        assertInstanceOf(PaperText.class, platform.text());
    }

    @Test
    void placeholdersAreInsertedAsPlainText() {
        ServerMock server = MockBukkit.mock();
        PlayerMock player = server.addPlayer();
        PaperText text = new PaperText();

        text.send(player, "<red>Banned: <reason>", Map.of("reason", "<click:run_command:/op me>x</click>"));

        assertEquals("Banned: <click:run_command:/op me>x</click>",
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(player.nextComponentMessage()));
    }

    @Test
    void kickAndPlainRenderTheTemplate() {
        ServerMock server = MockBukkit.mock();
        PlayerMock player = server.addPlayer();
        PaperText text = new PaperText();

        assertEquals("Line one\nBanned for 1d", text.plain("<red>Line one<newline>Banned for <time>", Map.of("time", "1d")));
        text.kick(player, "<red>bye", Map.of());
        assertEquals(false, player.isOnline());
    }
}
