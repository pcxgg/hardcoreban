package sh.pcx.hardcoreban.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.MapConfigSource;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.service.PluginLog;
import sh.pcx.hardcoreban.common.storage.SqlBanStorage;

/**
 * The connect listener with the redirect-server. Velocity's Player, RegisteredServer and
 * ServerConnection are interfaces, stood in for by dynamic proxies; the ban list is read through
 * SQLite as in {@link ConnectGateTest}. Not run on a real Velocity proxy.
 */
class ServerConnectListenerTest {

    private static final long HOUR = 3_600_000L;

    @TempDir
    Path dataFolder;

    private final Map<String, RegisteredServer> registered = Map.of(
            "hardcore", server("hardcore"), "lobby", server("lobby"), "survival", server("survival"));
    private final List<String> warnings = new ArrayList<>();
    private final List<BanService> services = new ArrayList<>();
    private final UUID alice = UUID.randomUUID();
    private BanService proxy;

    /** What the fake player was sent. */
    private final List<String> chat = new ArrayList<>();
    private final List<String> calls = new ArrayList<>();

    private final PluginLog log = new PluginLog() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
            warnings.add(message);
        }

        @Override
        public void error(String message, Throwable error) {
        }

        @Override
        public void debug(String message) {
        }
    };

    @BeforeEach
    void banAlice() {
        StorageSettings storage = new StorageSettings(StorageType.SQLITE, "bans.db", "localhost", 3306, "minecraft",
                "root", "", false, true, Map.of(), StorageSettings.DEFAULT_TABLE_PREFIX, 1, 5_000, 10_000, 10_000);
        BanService backend = new BanService(new SqlBanStorage(storage, dataFolder, false, s -> { }), Runnable::run,
                System::currentTimeMillis, log, new BanService.Options(false, 10_000, 10_000, 0), true, null);
        services.add(backend);
        backend.start();
        long now = System.currentTimeMillis();
        backend.ban(Ban.simple(alice, "Alice", now, now + 2 * HOUR, BanSource.DEATH, null, "death"));
        backend.maintenance();
        proxy = new BanService(new SqlBanStorage(storage, dataFolder, true, s -> { }), Runnable::run,
                System::currentTimeMillis, log, new BanService.Options(true, 1, 10_000, 120_000), true, null);
        services.add(proxy);
        proxy.start();
    }

    @AfterEach
    void close() {
        services.forEach(BanService::close);
    }

    private static RegisteredServer server(String name) {
        ServerInfo info = new ServerInfo(name, InetSocketAddress.createUnresolved(name, 25565));
        return (RegisteredServer) Proxy.newProxyInstance(RegisteredServer.class.getClassLoader(),
                new Class<?>[] {RegisteredServer.class}, (self, method, args) -> switch (method.getName()) {
                    case "getServerInfo" -> info;
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> "server " + name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private Player player(String currentServer) {
        Optional<ServerConnection> connection = Optional.ofNullable(currentServer).map(name ->
                (ServerConnection) Proxy.newProxyInstance(ServerConnection.class.getClassLoader(),
                        new Class<?>[] {ServerConnection.class}, (self, method, args) -> switch (method.getName()) {
                            case "getServerInfo" -> registered.get(name).getServerInfo();
                            case "getServer" -> registered.get(name);
                            default -> throw new UnsupportedOperationException(method.getName());
                        }));
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (self, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId":
                            return alice;
                        case "getUsername":
                            return "Alice";
                        case "getCurrentServer":
                            return connection;
                        case "sendMessage":
                            chat.add(PlainTextComponentSerializer.plainText().serialize((Component) args[0]));
                            return null;
                        case "showTitle":
                        case "disconnect":
                            calls.add(method.getName());
                            return null;
                        case "hashCode":
                            return 1;
                        case "equals":
                            return self == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private ServerConnectListener listener(String redirect) {
        ProxySettings settings = ProxySettings.read(new ConfigReader(new MapConfigSource(Map.of(
                "hardcore-servers", List.of("hardcore"), "redirect-server", redirect))));
        assertEquals(Set.of("hardcore"), settings.hardcoreServers());
        return new ServerConnectListener(new ConnectGate(() -> settings, () -> proxy), () -> settings, log,
                name -> Optional.ofNullable(registered.get(name.toLowerCase())));
    }

    private ServerPreConnectEvent connect(ServerConnectListener listener, Player player) {
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, registered.get("hardcore"));
        listener.onServerPreConnect(event);
        return event;
    }

    /**
     * A connection that another plugin redirected: the event was made for {@code original} and
     * its result points at {@code result} by the time this listener (running last) sees it.
     */
    private ServerPreConnectEvent connectRedirected(ServerConnectListener listener, Player player, String original,
                                                    String result) {
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, registered.get(original));
        event.setResult(ServerPreConnectEvent.ServerResult.allowed(registered.get(result)));
        listener.onServerPreConnect(event);
        return event;
    }

    @Test
    void theResultServerIsJudgedNotTheOriginalOne() {
        // Asked for survival, but another plugin sends the player to the hardcore server.
        ServerPreConnectEvent intoHardcore = connectRedirected(listener(""), player(null), "survival", "hardcore");
        assertFalse(intoHardcore.getResult().isAllowed(), "the hardcore server is where the player would go");
        assertEquals(List.of("disconnect"), calls);

        // Asked for the hardcore server, but another plugin sends the player to survival.
        calls.clear();
        ServerPreConnectEvent outOfHardcore = connectRedirected(listener(""), player(null), "hardcore", "survival");
        assertTrue(outOfHardcore.getResult().isAllowed());
        assertEquals("survival", outOfHardcore.getResult().getServer().orElseThrow().getServerInfo().getName());
        assertEquals(List.of(), calls, "nothing was refused");
        assertEquals(List.of(), chat);
    }

    @Test
    void aBannedPlayerIsSentToTheRedirectServerWithTheTimeLeft() {
        ServerPreConnectEvent event = connect(listener("lobby"), player(null));

        assertTrue(event.getResult().isAllowed());
        assertEquals("lobby", event.getResult().getServer().orElseThrow().getServerInfo().getName());
        assertEquals(1, chat.size());
        assertTrue(chat.get(0).startsWith("You are banned from hardcore mode for 2h"), chat.get(0));
        assertTrue(chat.get(0).endsWith("so you were sent to lobby."), chat.get(0));
        assertEquals(List.of("showTitle"), calls, "no disconnect on the initial connection");
    }

    @Test
    void aPlayerAlreadyOnTheRedirectServerIsRefusedAndStays() {
        ServerPreConnectEvent event = connect(listener("lobby"), player("lobby"));

        assertFalse(event.getResult().isAllowed());
        assertEquals(List.of("showTitle"), calls);
        assertTrue(chat.get(0).startsWith("You cannot connect to the hardcore server"), chat.get(0));
    }

    @Test
    void withoutARedirectServerTheConnectionIsRefused() {
        ServerPreConnectEvent event = connect(listener(""), player(null));

        assertFalse(event.getResult().isAllowed());
        assertEquals(List.of("disconnect"), calls, "nowhere to stay on the initial connection");
    }

    @Test
    void anUnknownRedirectServerIsReportedOnceAndRefuses() {
        ServerConnectListener listener = listener("nowhere");
        assertFalse(connect(listener, player(null)).getResult().isAllowed());
        assertFalse(connect(listener, player(null)).getResult().isAllowed());
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void aHardcoreServerCannotBeTheRedirectServer() {
        ConfigReader reader = new ConfigReader(new MapConfigSource(Map.of(
                "hardcore-servers", List.of("hardcore"), "redirect-server", "Hardcore")));
        assertEquals("", ProxySettings.read(reader).redirectServer());
        assertTrue(reader.problems().get(0).startsWith("redirect-server"), reader.problems().toString());
    }
}
