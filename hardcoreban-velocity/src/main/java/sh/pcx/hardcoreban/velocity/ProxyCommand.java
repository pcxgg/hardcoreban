package sh.pcx.hardcoreban.velocity;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.service.BanService;

/**
 * {@code /vhardcoreban} ({@code /vhcb}): read-only views of the ban list the proxy enforces,
 * plus reload. Bans are issued and lifted on the backend servers. Every answer comes from the
 * in-memory cache, so nothing here waits for the database.
 */
public final class ProxyCommand implements SimpleCommand {

    public static final String PERMISSION = "hardcoreban.admin";
    static final int PAGE_SIZE = 10;
    private static final List<String> SUBCOMMANDS = List.of("check", "list", "status", "reload");

    private final HardcoreBanVelocity plugin;

    public ProxyCommand(HardcoreBanVelocity plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "check" -> check(source, args);
            case "list" -> list(source, args);
            case "status" -> status(source);
            case "reload" -> reload(source);
            default -> help(source);
        }
    }

    @Override
    public CompletableFuture<List<String>> suggestAsync(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            return CompletableFuture.completedFuture(
                    SUBCOMMANDS.stream().filter(s -> s.startsWith(prefix)).toList());
        }
        BanService service = plugin.service();
        if (args.length == 2 && args[0].equalsIgnoreCase("check") && service != null) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> names = new ArrayList<>();
            for (Ban ban : service.activeBans()) {
                if (ban.name().toLowerCase(Locale.ROOT).startsWith(prefix) && names.size() < 50) {
                    names.add(ban.name());
                }
            }
            return CompletableFuture.completedFuture(names);
        }
        return CompletableFuture.completedFuture(List.of());
    }

    private void help(CommandSource source) {
        send(source, "<gold>HardcoreBan (proxy) <gray>- bans are issued on the backend servers");
        send(source, "<yellow>/vhardcoreban check <player> <gray>- show a player's ban");
        send(source, "<yellow>/vhardcoreban list [page] <gray>- list active bans");
        send(source, "<yellow>/vhardcoreban status <gray>- database and enforcement status");
        send(source, "<yellow>/vhardcoreban reload <gray>- reload config.yml");
    }

    private boolean requireStorage(CommandSource source) {
        if (plugin.service() == null) {
            send(source, "<red>The proxy enforces no bans: storage.type is none (or sqlite) in config.yml.");
            return false;
        }
        return true;
    }

    private void check(CommandSource source, String[] args) {
        if (args.length < 2) {
            send(source, "<red>Usage: /vhardcoreban check <player>");
            return;
        }
        if (!requireStorage(source)) {
            return;
        }
        BanService service = plugin.service();
        Optional<Ban> ban = service.activeBan(args[1]);
        if (ban.isEmpty()) {
            send(source, "<green><player> is not banned.", Map.of("player", args[1]));
            return;
        }
        Ban b = ban.get();
        String mode = b.keepsOut() ? "banned" : "spectating (let through)";
        send(source, "<red><player> is <mode> for <time>.", Map.of("player", b.name(), "mode", mode,
                "time", ProxyText.timeLeft(b.remainingMillis(service.now()))));
        if (b.reason() != null && !b.reason().isBlank()) {
            send(source, "<gray>Reason: <reason>", Map.of("reason", b.reason()));
        }
    }

    private void list(CommandSource source, String[] args) {
        if (!requireStorage(source)) {
            return;
        }
        int page = 1;
        if (args.length >= 2) {
            try {
                page = Math.max(1, Integer.parseInt(args[1]));
            } catch (NumberFormatException e) {
                send(source, "<red>Not a page number: <value>", Map.of("value", args[1]));
                return;
            }
        }
        BanService service = plugin.service();
        List<Ban> bans = service.activeBans();
        if (bans.isEmpty()) {
            send(source, "<green>No active bans.");
            return;
        }
        int pages = (bans.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        page = Math.min(page, pages);
        send(source, "<gold>Active bans (<count>), page <page>/<pages>:", Map.of("count",
                String.valueOf(bans.size()), "page", String.valueOf(page), "pages", String.valueOf(pages)));
        long now = service.now();
        for (Ban ban : bans.subList((page - 1) * PAGE_SIZE, Math.min(bans.size(), page * PAGE_SIZE))) {
            send(source, "<yellow><player> <gray>- <time>", Map.of("player", ban.name(),
                    "time", ProxyText.timeLeft(ban.remainingMillis(now))));
        }
    }

    private void status(CommandSource source) {
        var settings = plugin.settings();
        send(source, "<gold>HardcoreBan <version> (proxy)", Map.of("version", BuildConstants.VERSION));
        send(source, "<gray>Hardcore servers: <white><servers>", Map.of("servers",
                settings.hardcoreServers().isEmpty() ? "none" : String.join(", ", settings.hardcoreServers())));
        send(source, "<gray>Storage: <white><storage>", Map.of("storage", settings.storage().describe()));
        BanService service = plugin.service();
        if (service == null) {
            send(source, "<yellow>Not enforcing: the proxy needs the backend servers' MySQL/MariaDB database.");
            return;
        }
        BanService.Status status = service.status();
        send(source, "<gray>Connected: <white><connected></white>, ban list <white><known></white>, "
                + "fail-closed <white><failclosed>", Map.of(
                "connected", String.valueOf(status.connected()),
                "known", service.isKnown() ? "current" : "unknown",
                "failclosed", String.valueOf(service.failClosed())));
        send(source, "<gray>Active bans: <white><bans></white>, last read <white><age></white> ago, "
                + "database clock offset <white><offset> ms", Map.of(
                "bans", String.valueOf(status.activeBans()),
                "age", status.lastSyncAgeMs() < 0 ? "never" : ProxyText.timeLeft(status.lastSyncAgeMs()),
                "offset", String.valueOf(status.clockOffsetMs())));
        if (status.lastError() != null) {
            send(source, "<red>Last error: <error>", Map.of("error", status.lastError()));
        }
    }

    private void reload(CommandSource source) {
        HardcoreBanVelocity.ReloadResult result = plugin.reload();
        if (result.error() != null) {
            send(source, "<red>Reload failed, the previous settings stay active: <error>",
                    Map.of("error", result.error()));
            return;
        }
        send(source, "<green>Reloaded config.yml.");
        for (String problem : result.problems()) {
            send(source, "<yellow>config.yml: <problem>", Map.of("problem", problem));
        }
        if (result.storageChanged()) {
            send(source, "<yellow>The storage section changed; restart the proxy to apply it.");
        }
    }

    private static void send(CommandSource source, String template) {
        source.sendMessage(ProxyText.render(template));
    }

    private static void send(CommandSource source, String template, Map<String, String> placeholders) {
        source.sendMessage(ProxyText.render(template, placeholders));
    }
}
