package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** command-hooks: console commands on ban events, and replacing the ban with commands. */
class CommandHooksTest extends PluginTestSupport {

    /** Every run of /record, as "args...", and whether the console ran it. */
    private final List<String> recorded = new CopyOnWriteArrayList<>();

    @BeforeEach
    void registerRecorder() {
        server.getCommandMap().register("test", new Command("record") {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                recorded.add((sender instanceof ConsoleCommandSender ? "" : "NOT CONSOLE ") + String.join(" ", args));
                return true;
            }
        });
    }

    private void configure(UnaryOperator<String> edit) throws IOException {
        restartWithConfig(edit);
        awaitLoaded();
    }

    private static UnaryOperator<String> hook(String name, String command) {
        return config -> config.replace("  " + name + ": []", "  " + name + ":\n    - \"" + command + "\"");
    }

    @Test
    void onBanRunsWithSanitisedValues() throws IOException {
        configure(hook("on-ban", "/record ban {player} {duration_compact} {source} {reason}"));
        join("Alice");

        console("hcb ban Alice 1d2h x; op Alice\n@a");

        assertEquals(List.of(), recorded, "on the next tick, not inside the command");
        server.getScheduler().performOneTick();
        assertEquals(List.of("ban Alice 1d2h admin x op Alice a"), recorded);
    }

    @Test
    void onReturnRunsOnceWhenTheBannedPlayerComesBack() throws IOException {
        configure(hook("on-return", "record back {player}"));
        PlayerMock alice = join("Alice");
        console("hcb ban Alice 1h");
        server.getScheduler().performOneTick();
        alice.disconnect();
        console("hcb unban Alice");

        alice.reconnect();
        server.getScheduler().performOneTick();
        assertEquals(List.of("back Alice"), recorded);

        alice.disconnect();
        alice.reconnect();
        server.getScheduler().performOneTick();
        assertEquals(List.of("back Alice"), recorded, "only the first return");
    }

    @Test
    void onReviveAndOnLifeLost() throws IOException {
        configure(config -> hook("on-life-lost", "record lost {player} {lives} {max} {cause}")
                .andThen(hook("on-revive", "record revived {player} by {by}")).apply(config)
                .replace("lives:\n  enabled: false", "lives:\n  enabled: true")
                .replace("  starting: 3", "  starting: 2"));
        PlayerMock alice = join("Alice");

        alice.setHealth(0);
        server.getScheduler().performOneTick();
        assertEquals(List.of("lost Alice 1 3 unknown"), recorded);
        alice.respawn();

        alice.setHealth(0);
        server.getScheduler().performTicks(60);
        assertEquals("lost Alice 0 3 unknown", recorded.get(1), "the last life too");
        assertTrue(banned(alice.getUniqueId()));
        alice.disconnect();

        console("hcb revive Alice");
        server.getScheduler().performOneTick();
        assertEquals("revived Alice by CONSOLE", recorded.get(2));
    }

    @Test
    void replaceBanRunsTheCommandsInsteadOfBanning() throws IOException {
        configure(config -> config
                .replace("  replace-ban:\n    enabled: false", "  replace-ban:\n    enabled: true")
                .replace("tempban {player} {duration_compact} Died in hardcore mode",
                        "record tempban {player} {duration_compact}"));
        PlayerMock alice = join("Alice");

        alice.setHealth(0);
        server.getScheduler().performTicks(80);

        assertFalse(banned(alice.getUniqueId()));
        assertTrue(alice.isOnline(), "not kicked by HardcoreBan");
        assertEquals(List.of("tempban Alice 1d"), recorded);
        assertEquals(1, plugin.service().stats(alice.getUniqueId()).orElseThrow().bans(), "still counted");
    }
}
