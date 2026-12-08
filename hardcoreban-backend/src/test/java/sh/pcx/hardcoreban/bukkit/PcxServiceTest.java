package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * The PCX service's notices in the running plugin: a local HTTP server stands in for
 * api.pcx.sh, and the plugin is restarted pointing at it.
 */
class PcxServiceTest extends PluginTestSupport {

    private HttpServer http;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile long delayMs;
    private String previousServiceUrl;

    @AfterEach
    void stopHttp() {
        if (http != null) {
            http.stop(0);
        }
        if (previousServiceUrl != null) {
            System.setProperty(HardcoreBanPlugin.SERVICE_URL_PROPERTY, previousServiceUrl);
        }
    }

    /** Serves {@code record} as the plugin's record on the PCX service. */
    private String startHttp(String record) throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + exchange.getRequestHeaders().getFirst("User-Agent"));
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = record.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.setExecutor(Executors.newCachedThreadPool());
        http.start();
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    /** Points the plugin at the stand-in service and restarts it with {@code edit} applied to config.yml. */
    private void restartAgainst(String base, UnaryOperator<String> edit) throws IOException {
        previousServiceUrl = System.getProperty(HardcoreBanPlugin.SERVICE_URL_PROPERTY);
        System.setProperty(HardcoreBanPlugin.SERVICE_URL_PROPERTY, base);
        restartWithConfig(edit);
        awaitLoaded();
    }

    /** A record saying 99.0.0 is out, with an announcement for every version and one known problem. */
    private static final String RECORD = """
            {"name": "HardcoreBan", "latest": "99.0.0", "latest_url": "https://example.org/get",
             "latest_notes": "Everything is faster.",
             "announcements": [{"id": "hello", "level": "info", "text": "Hello admins."},
                               {"id": "old-only", "level": "critical", "text": "Not for you.", "max_version": "0.0.1"}],
             "compatibility": {"minecraft": {"1.0": "98.0.0"}},
             "unsafe_versions": [{"range": ">=0.0.0", "reason": "it is a test", "fixed_in": "99.0.0"}],
             "changelog": []}
            """;

    private PlayerMock admin() {
        PlayerMock admin = server.addPlayer("Admin");
        admin.setOp(true);
        admin.disconnect();
        admin.reconnect();
        return admin;
    }

    @Test
    void adminsAreToldWhatTheServiceSaysWhenTheyJoin() throws IOException {
        String base = startHttp(RECORD);
        restartAgainst(base, config -> config);
        await("the service's answer", () -> plugin.serviceClient().info().isPresent());

        PlayerMock admin = admin();
        PlayerMock player = server.addPlayer("Player");

        List<String> told = lines(admin);
        String version = plugin.getPluginMeta().getVersion();
        assertTrue(told.contains("HardcoreBan 99.0.0 is available; this server runs " + version
                + ". https://example.org/get"), told.toString());
        assertTrue(told.contains("HardcoreBan news: Hello admins. https://docs.pcx.sh/hardcoreban/"), told.toString());
        assertTrue(told.contains("HardcoreBan " + version + " has a known problem: it is a test. Update to 99.0.0. "
                + "https://docs.pcx.sh/hardcoreban/"), told.toString());
        assertFalse(told.stream().anyMatch(line -> line.contains("Not for you")), "filtered by version");
        assertFalse(told.stream().anyMatch(line -> line.contains("does not support")), "another Minecraft version");
        assertEquals(List.of(), lines(player));

        admin.disconnect();
        admin.reconnect();
        assertFalse(lines(admin).stream().anyMatch(line -> line.contains("Hello admins")),
                "an announcement is shown once per start");
        assertTrue(Files.readString(plugin.getDataFolder().toPath().resolve("announcements-shown.txt")).contains("hello"));

        assertEquals(List.of("GET /v1/plugins/hardcoreban HardcoreBan/" + version), requests,
                "one anonymous request, and joins never ask again");
    }

    @Test
    void anAdminOnAMinecraftVersionTheReleaseDoesNotSupportIsWarned() throws IOException {
        String minecraft = plugin.minecraftVersion();
        String base = startHttp(RECORD.replace("\"1.0\": \"98.0.0\"", "\"" + minecraft + "\": \"98.0.0\""));
        restartAgainst(base, config -> config);
        await("the service's answer", () -> plugin.serviceClient().info().isPresent());

        assertTrue(lines(admin()).contains("HardcoreBan " + plugin.getPluginMeta().getVersion()
                + " does not support Minecraft " + minecraft + "; 98.0.0 or newer does. https://example.org/get"));
    }

    @Test
    void theServiceIsNeverAskedWhileItIsSwitchedOff() throws IOException {
        String base = startHttp(RECORD);
        restartAgainst(base, config -> config.replaceFirst("(?m)^  enabled: true(\\R  # Tell admins)",
                "  enabled: false$1"));
        assertFalse(plugin.settings().service().enabled(), "the switch was found");

        PlayerMock admin = admin();
        server.getScheduler().performTicks(40);

        assertEquals(List.of(), requests);
        assertTrue(plugin.serviceClient().info().isEmpty());
        assertFalse(lines(admin).stream().anyMatch(line -> line.contains("is available")));
    }

    @Test
    void aReloadThatSwitchesTheServiceOnAsksAtOnce() throws IOException {
        String base = startHttp(RECORD);
        restartAgainst(base, config -> config.replaceFirst("(?m)^  enabled: true(\\R  # Tell admins)",
                "  enabled: false$1"));
        server.getScheduler().performTicks(40);
        assertEquals(List.of(), requests);

        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, Files.readString(config).replaceFirst("(?m)^  enabled: false(\\R  # Tell admins)",
                "  enabled: true$1"));
        assertEquals(null, plugin.reload().error());
        assertTrue(plugin.settings().service().enabled(), "the switch was found");

        await("the service's answer", () -> plugin.serviceClient().info().isPresent());
        assertEquals(1, requests.size(), "asked at once, not after six hours");
    }

    @Test
    void anUnreachableServiceChangesNothing() {
        // The test JVM points the client at port 1, where nothing listens.
        PlayerMock admin = admin();

        assertTrue(plugin.isEnabled());
        assertTrue(plugin.serviceClient().info().isEmpty());
        assertEquals(List.of(), lines(admin));
    }

    @Test
    void aSlowServiceHoldsUpNothing() throws IOException {
        delayMs = 8_000;
        String base = startHttp(RECORD);
        long started = System.nanoTime();
        restartAgainst(base, config -> config);
        PlayerMock admin = admin();
        console("hardcoreban info");

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 4_000,
                "the start and the join did not wait for the service");
        assertTrue(plugin.isEnabled());
        assertEquals(List.of(), lines(admin));
        assertTrue(consoleLines().get(0).startsWith("HardcoreBan " + plugin.getPluginMeta().getVersion()));
        assertTrue(plugin.serviceClient().info().isEmpty());
    }
}
