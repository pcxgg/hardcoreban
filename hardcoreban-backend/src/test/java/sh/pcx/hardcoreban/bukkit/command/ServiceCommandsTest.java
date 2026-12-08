package sh.pcx.hardcoreban.bukkit.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;
import sh.pcx.hardcoreban.bukkit.service.ErrorReports;
import sh.pcx.hardcoreban.common.pcxapi.ServiceClient;

/**
 * {@code /hardcoreban changelog}, {@code language download} and {@code report} against a local HTTP
 * server standing in for api.pcx.sh.
 */
class ServiceCommandsTest extends PluginTestSupport {

    private static final String RECORD = """
            {"name": "HardcoreBan", "latest": "1.2.0", "latest_url": "https://example.org/get",
             "announcements": [], "compatibility": {"minecraft": {}}, "unsafe_versions": [],
             "changelog": [{"version": "1.2.0", "date": "2026-12-05", "notes": ["Folia support.", "Faster."]},
                           {"version": "1.1.0", "date": "2026-11-01", "notes": ["First."]}]}
            """;
    private static final String GERMAN = "no-permission: \"<red>Keine Berechtigung.\"\n";

    private HttpServer http;
    private String previousServiceUrl;
    private final List<String> reports = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startService() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", this::answer);
        http.start();
        previousServiceUrl = System.getProperty(HardcoreBanPlugin.SERVICE_URL_PROPERTY);
        System.setProperty(HardcoreBanPlugin.SERVICE_URL_PROPERTY, "http://127.0.0.1:" + http.getAddress().getPort());
        restartWithConfig(config -> config);
    }

    @AfterEach
    void stopService() {
        http.stop(0);
        if (previousServiceUrl != null) {
            System.setProperty(HardcoreBanPlugin.SERVICE_URL_PROPERTY, previousServiceUrl);
        }
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        byte[] body;
        int status = 200;
        if (path.equals("/v1/plugins/hardcoreban")) {
            body = RECORD.getBytes(StandardCharsets.UTF_8);
        } else if (path.equals("/v1/plugins/hardcoreban/translations/de")) {
            body = GERMAN.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Pcx-Sha256", ServiceClient.sha256(body));
        } else if (path.equals("/v1/reports") && exchange.getRequestMethod().equals("POST")) {
            reports.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            body = "{\"id\":\"abc\",\"url\":\"https://paste.pcx.sh/abc\",\"expires\":\"x\"}".getBytes(StandardCharsets.UTF_8);
            status = 201;
        } else {
            body = "{\"error\":{\"code\":\"not_found\"}}".getBytes(StandardCharsets.UTF_8);
            status = 404;
        }
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @Test
    void theChangelogListsTheRecentReleases() {
        await("the service's answer", () -> plugin.serviceClient().info().isPresent());
        consoleLines();

        console("hardcoreban changelog");

        List<String> lines = consoleLines();
        assertTrue(lines.get(0).startsWith("HardcoreBan releases (this server runs "), lines.toString());
        assertEquals(List.of("1.2.0 2026-12-05", " - Folia support.", " - Faster.", "1.1.0 2026-11-01", " - First."),
                lines.subList(1, lines.size()));
    }

    @Test
    void aTranslationIsDownloadedCheckedAndSaved() throws IOException {
        console("hardcoreban language download de");
        awaitConsole("Saved messages_de.yml");

        Path file = plugin.getDataFolder().toPath().resolve("messages_de.yml");
        assertTrue(Files.readString(file).endsWith(GERMAN));

        // Switching to it is the admin's choice, and a reload applies it.
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("language: \"en\"", "language: \"de\""));
        console("hardcoreban reload");
        assertEquals("de", plugin.settings().language());
        PlayerMock player = server.addPlayer("Alice");
        player.performCommand("hardcoreban reload");
        assertEquals(List.of("Keine Berechtigung."), lines(player));
    }

    @Test
    void downloadingOverTheBundledCopyMakesNoBackup() throws IOException {
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("language: \"en\"", "language: \"de\""));
        console("hardcoreban reload");
        Path file = plugin.getDataFolder().toPath().resolve("messages_de.yml");
        assertTrue(Files.readString(file).contains("MACHINE-DRAFTED"), "the bundled copy was written");
        consoleLines();

        console("hardcoreban language download de");
        awaitConsole("messages_de.yml");

        assertTrue(Files.readString(file).endsWith(GERMAN));
        try (var files = Files.list(plugin.getDataFolder().toPath())) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().contains(".backup-")), "no backup");
        }
    }

    @Test
    void aMissingTranslationOrEnglishIsSaidAndNothingIsWritten() {
        console("hardcoreban language download fr");
        awaitConsole("could not be downloaded");
        console("hardcoreban language download en");
        awaitConsole("English is built in");
        assertFalse(Files.exists(plugin.getDataFolder().toPath().resolve("messages_fr.yml")));
    }

    @Test
    void aReportIsShownFirstAndOnlySentOnConfirm() throws Exception {
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("password: \"\"", "password: \"hunter2\""));
        plugin.getLogger().log(java.util.logging.Level.SEVERE, "Something broke",
                new IllegalStateException("store closed"));

        console("hardcoreban report after a reload");
        awaitConsole("report confirm");
        List<String> preview = consoleLines();
        assertTrue(preview.stream().anyMatch(line -> line.contains("SEVERE: Something broke")), preview.toString());
        assertTrue(preview.stream().anyMatch(line -> line.contains(ErrorReports.PREVIEW_FILE)), preview.toString());
        String file = Files.readString(plugin.getDataFolder().toPath().resolve(ErrorReports.PREVIEW_FILE));
        assertTrue(file.contains("java.lang.IllegalStateException: store closed"));
        assertFalse(file.contains("hunter2"));
        assertTrue(reports.isEmpty(), "nothing is sent before the confirm");

        console("hardcoreban report confirm");
        awaitConsole("Report sent: https://paste.pcx.sh/abc");

        assertEquals(1, reports.size());
        assertFalse(reports.get(0).contains("hunter2"));
        assertTrue(reports.get(0).contains("\"notes\":\"after a reload\""));

        console("hardcoreban report confirm");
        awaitConsole("No report is waiting");
        assertEquals(1, reports.size(), "a confirm sends once");
    }

    @Test
    void aSwitchedOffCommandSaysWhichSwitchAndIsLeftOutOfHelpAndCompletion() throws IOException {
        restartWithConfig(config -> config.replace("  reports: true", "  reports: false")
                .replace("  languages: true", "  languages: false"));
        consoleLines();
        console("hardcoreban report");
        console("hardcoreban language download de");
        List<String> lines = consoleLines();
        assertEquals("This needs the PCX service, which is switched off in config.yml (service.reports).", lines.get(0));
        assertEquals("This needs the PCX service, which is switched off in config.yml (service.languages).",
                lines.get(1));
        assertTrue(reports.isEmpty());

        HardcoreBanCommand command = new HardcoreBanCommand(plugin);
        assertEquals(List.of(), command.complete(server.getConsoleSender(), new String[] {"rep"}));
        assertEquals(List.of(), command.complete(server.getConsoleSender(), new String[] {"lang"}));
        console("hardcoreban help");
        List<String> help = consoleLines();
        assertTrue(help.stream().noneMatch(line -> line.contains(" report ") || line.contains(" language ")),
                help.toString());

        // Without the permission it stays a plain refusal.
        PlayerMock player = server.addPlayer("Alice");
        player.performCommand("hardcoreban report");
        assertEquals(List.of("You don't have permission to do that."), lines(player));
    }

    @Test
    void theMasterSwitchIsNamedWhenTheServiceIsOff() throws IOException {
        restartWithConfig(config -> config.replaceFirst("(?m)^  enabled: true(\\R  # Tell admins)",
                "  enabled: false$1"));
        assertFalse(plugin.settings().service().enabled(), "the switch was found");
        consoleLines();
        console("hardcoreban changelog");
        assertEquals(List.of("This needs the PCX service, which is switched off in config.yml (service.enabled)."),
                consoleLines());
    }

    @Test
    void theCommandsAreCompletedAndListedInHelp() {
        HardcoreBanCommand command = new HardcoreBanCommand(plugin);
        assertEquals(List.of("changelog"), command.complete(server.getConsoleSender(), new String[] {"cha"}));
        assertEquals(List.of("download"), command.complete(server.getConsoleSender(), new String[] {"language", ""}));
        assertEquals(List.of("confirm"), command.complete(server.getConsoleSender(), new String[] {"report", "c"}));

        consoleLines();
        console("hardcoreban help");
        List<String> help = consoleLines();
        assertTrue(help.contains("/hardcoreban changelog - Show the recent HardcoreBan releases"), help.toString());
        assertTrue(help.contains("/hardcoreban language download <code> - Download a translation of these messages"),
                help.toString());
        assertTrue(help.contains("/hardcoreban report [notes] | confirm - Send the last error to the HardcoreBan "
                + "author (you see it first)"), help.toString());

        PlayerMock player = server.addPlayer("Alice");
        assertEquals(List.of(), command.complete(player, new String[] {"rep"}), "admins only");
    }
}
