package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.command.ConsoleCommandSenderMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;

/**
 * Test kit: a MockBukkit server with HardcoreBan enabled on SQLite in a temporary data folder. The
 * BanService works for real (storage thread, SQLite file); helpers tick the server while
 * waiting for it.
 */
public abstract class PluginTestSupport {

    protected ServerMock server;
    protected HardcoreBanPlugin plugin;
    protected World world;
    protected World nether;
    protected World lobby;

    @BeforeEach
    void startServer() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        nether = server.addSimpleWorld("world_nether");
        lobby = server.addSimpleWorld("lobby");
        plugin = MockBukkit.load(HardcoreBanPlugin.class);
        awaitLoaded();
    }

    @AfterEach
    void stopServer() {
        MockBukkit.unmock();
    }

    protected void awaitLoaded() {
        await("the ban list to load", () -> plugin.service().status().loaded());
    }

    /** Ticks the server until {@code condition} holds; fails after 10 s. */
    protected void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("Timed out waiting for " + what);
            }
            server.getScheduler().performOneTick();
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail(e);
            }
        }
    }

    /** Waits until every queued database write has been saved. */
    protected void awaitSaved() {
        await("pending writes to be saved", () -> plugin.service().status().pendingWrites() == 0);
    }

    /** Disables the plugin, rewrites config.yml, and enables it again. */
    protected void restartWithConfig(UnaryOperator<String> edit) throws IOException {
        server.getPluginManager().disablePlugin(plugin);
        Path config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, edit.apply(Files.readString(config, StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        server.getPluginManager().enablePlugin(plugin);
    }

    protected PlayerMock join(String name) {
        PlayerMock player = server.addPlayer(name);
        player.teleport(new Location(world, 0, 64, 0));
        return player;
    }

    protected Ban adminBan(PlayerMock player, long millis) {
        long now = plugin.service().now();
        Ban ban = Ban.simple(player.getUniqueId(), player.getName(), now, now + millis, BanSource.ADMIN, "test", "test");
        plugin.service().ban(ban);
        return ban;
    }

    protected boolean banned(UUID uuid) {
        return plugin.service().activeBan(uuid).isPresent();
    }

    private final List<String> consoleBuffer = new ArrayList<>();

    /** Runs a command as the console. */
    protected void console(String commandLine) {
        server.dispatchCommand(server.getConsoleSender(), commandLine);
    }

    private void drainConsole() {
        ConsoleCommandSenderMock console = server.getConsoleSender();
        Component message;
        while ((message = console.nextComponentMessage()) != null) {
            consoleBuffer.add(plain(message));
        }
    }

    /** Everything the console was sent since the last call, as plain text. */
    protected List<String> consoleLines() {
        drainConsole();
        List<String> lines = List.copyOf(consoleBuffer);
        consoleBuffer.clear();
        return lines;
    }

    /** Ticks until the console was sent a line containing {@code fragment}; keeps the lines. */
    protected void awaitConsole(String fragment) {
        await("a console message containing '" + fragment + "'", () -> {
            drainConsole();
            return consoleBuffer.stream().anyMatch(line -> line.contains(fragment));
        });
    }

    protected static List<String> lines(PlayerMock player) {
        List<String> lines = new ArrayList<>();
        Component message;
        while ((message = player.nextComponentMessage()) != null) {
            lines.add(plain(message));
        }
        return lines;
    }

    protected static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
