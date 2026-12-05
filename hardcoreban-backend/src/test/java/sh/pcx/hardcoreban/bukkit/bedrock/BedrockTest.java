package sh.pcx.hardcoreban.bukkit.bedrock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.geysermc.floodgate.api.FloodgateApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;

/** Floodgate awareness: Bedrock names with or without the prefix in commands and completion. */
class BedrockTest extends PluginTestSupport {

    /** Xbox gamertag to Floodgate UUID, as Geyser's global API would answer. */
    private static final Map<String, UUID> XBOX = Map.of("Alex", new UUID(0, 2535428372512345L));

    @BeforeEach
    void installFloodgate() throws ReflectiveOperationException {
        FloodgateApi.Holder.api = new FloodgateApi() {
            @Override
            public String getPlayerPrefix() {
                return ".";
            }

            @Override
            public CompletableFuture<UUID> getUuidFor(String gamertag) {
                // Floodgate answers from another thread.
                return CompletableFuture.supplyAsync(() -> XBOX.get(gamertag));
            }
        };
        plugin.setBedrock(FloodgateBedrock.load(getClass().getClassLoader()));
    }

    @AfterEach
    void removeFloodgate() {
        FloodgateApi.Holder.api = null;
    }

    @Test
    void theReflectionBridgeReadsTheApi() throws Exception {
        Bedrock bedrock = plugin.bedrock();
        assertTrue(bedrock.available());
        assertEquals(".", bedrock.prefix());
        assertEquals(Optional.of(XBOX.get("Alex")), bedrock.uuidFor("Alex").get());
        assertEquals(Optional.empty(), bedrock.uuidFor("Nobody").get());
        assertTrue(bedrock.isBedrock(XBOX.get("Alex")));
        assertFalse(bedrock.isBedrock(UUID.randomUUID()));
        assertEquals(".Steve", bedrock.withPrefix("Steve"));
        assertEquals(".Steve", bedrock.withPrefix(".Steve"));
        assertEquals("Steve", bedrock.withoutPrefix(".Steve"));
        assertTrue(bedrock.matches(".Steve", "st"));
        assertTrue(bedrock.matches(".Steve", ".st"));
        assertFalse(bedrock.matches("Steve", ".st"));
    }

    @Test
    void withoutFloodgateTheBridgeIsOff() {
        assertFalse(Bedrock.NONE.available());
        assertEquals("Steve", Bedrock.NONE.withPrefix("Steve"));
        assertTrue(Bedrock.NONE.matches("Steve", "st"));
        assertFalse(Bedrock.NONE.matches(".Steve", "st"));
        assertEquals(Bedrock.NONE, Bedrock.detect(server.getPluginManager(), plugin.log()));
    }

    @Test
    void anOnlineBedrockPlayerIsFoundWithoutThePrefix() {
        PlayerMock steve = join(".Steve");

        console("hcb ban steve 1h");

        assertTrue(banned(steve.getUniqueId()));
    }

    @Test
    void anOfflineBedrockPlayerIsFoundInTheCacheWithoutThePrefix() {
        PlayerMock steve = join(".Steve");
        awaitSaved();
        steve.disconnect();
        consoleLines();

        console("hcb check Steve");

        assertEquals(List.of(".Steve is not banned."), consoleLines());
    }

    @Test
    void anUnknownPrefixedNameIsAskedFromFloodgate() {
        console("hcb ban .Alex 1d");

        await("the Floodgate lookup", () -> banned(XBOX.get("Alex")));
        assertEquals(".Alex", plugin.service().activeBan(XBOX.get("Alex")).orElseThrow().name());
    }

    @Test
    void anUnknownNameWithoutThePrefixIsNotSentToFloodgate() {
        console("hcb ban Alex 1d");
        awaitConsole("No player named Alex");
        assertFalse(banned(XBOX.get("Alex")));
    }

    @Test
    void completionMatchesBedrockNamesWithoutThePrefix() {
        PlayerMock steve = join(".Steve");
        join("Stella");
        awaitSaved();
        steve.disconnect();

        assertEquals(List.of(".Steve", "Stella"), server.getCommandTabComplete(server.getConsoleSender(),
                "hcb check ste"));
    }

    @Test
    void infoShowsThePrefix() {
        console("hcb info");
        assertTrue(consoleLines().stream().anyMatch(line -> line.startsWith("Bedrock players (Floodgate)")));
    }
}
