package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** Ban events reach the Discord webhook. A local HTTP server stands in for Discord. */
class WebhookTest extends PluginTestSupport {

    private HttpServer discord;
    private final LinkedBlockingQueue<String> bodies = new LinkedBlockingQueue<>();

    private void startDiscord(String extra) throws IOException {
        discord = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        discord.createContext("/api/webhooks/1/x", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        discord.start();
        String url = "http://127.0.0.1:" + discord.getAddress().getPort() + "/api/webhooks/1/x";
        restartWithConfig(config -> config
                .replace("webhooks:\n  enabled: false", "webhooks:\n  enabled: true")
                .replace("  url: \"\"", "  url: \"" + url + "\"")
                + extra);
        awaitLoaded();
    }

    @AfterEach
    void stopDiscord() {
        if (discord != null) {
            discord.stop(0);
        }
    }

    /** Ticks the server until a webhook arrives. */
    private String next() {
        String[] body = new String[1];
        await("a webhook", () -> (body[0] = bodies.poll()) != null);
        assertNotNull(body[0]);
        return body[0];
    }

    @Test
    void banPardonAndDeathAreReported() throws Exception {
        startDiscord("");
        join("Alice");

        console("hcb ban Alice 2h being rude");
        String ban = next();
        assertTrue(ban.contains("Alice was banned"), ban);
        assertTrue(ban.contains("2h (admin)"), ban);
        assertTrue(ban.contains("being rude"), ban);

        console("hcb unban Alice served");
        String unban = next();
        assertTrue(unban.contains("Alice was pardoned"), unban);
        assertTrue(unban.contains("served"), unban);

        PlayerMock bob = join("Bob");
        bob.setHealth(0);
        String death = next();
        assertTrue(death.contains("Bob was banned"), death);
        assertTrue(death.contains("(death)"), death);
    }

    @Test
    void expiryIsReported() throws Exception {
        startDiscord("");
        PlayerMock alice = join("Alice");
        alice.disconnect();
        adminBan(alice, 300);
        // adminBan goes straight to the service, which sends nothing; only the expiry is reported.
        String expired = next();
        assertTrue(expired.contains("Alice's ban has ended"), expired);
    }

    @Test
    void switchedOffEventsAreNotSent() throws Exception {
        startDiscord("");
        restartWithConfig(config -> config.replace("  ban:\n    enabled: true", "  ban:\n    enabled: false"));
        awaitLoaded();
        join("Alice");
        console("hcb ban Alice 2h");
        assertNull(bodies.poll(500, TimeUnit.MILLISECONDS));
    }
}
