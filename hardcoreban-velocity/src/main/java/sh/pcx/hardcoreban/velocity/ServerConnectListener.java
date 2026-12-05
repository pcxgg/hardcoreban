package sh.pcx.hardcoreban.velocity;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.service.PluginLog;

/**
 * Refuses connections of banned players to the hardcore servers, or sends them to the
 * redirect-server (a lobby) instead.
 */
public final class ServerConnectListener {

    private static final Title.Times TITLE_TIMES =
            Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(3000), Duration.ofMillis(500));

    private final ConnectGate gate;
    private final Supplier<ProxySettings> settings;
    private final PluginLog log;
    private final Function<String, Optional<RegisteredServer>> servers;
    private volatile String lastMissingRedirect;

    /** @param servers looks up a registered server by name ({@code ProxyServer::getServer}) */
    public ServerConnectListener(ConnectGate gate, Supplier<ProxySettings> settings, PluginLog log,
                                 Function<String, Optional<RegisteredServer>> servers) {
        this.gate = gate;
        this.settings = settings;
        this.log = log;
        this.servers = servers;
    }

    /**
     * Runs last, so it judges the server the player is really about to be sent to: the
     * current result's server, which other plugins may have changed from the original one.
     * (Higher priorities run first; the lowest runs last.)
     */
    @Subscribe(priority = Short.MIN_VALUE)
    public void onServerPreConnect(ServerPreConnectEvent event) {
        if (!event.getResult().isAllowed()) {
            return;
        }
        Optional<RegisteredServer> target = event.getResult().getServer();
        if (target.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        String serverName = target.get().getServerInfo().getName();
        ConnectGate.Decision decision = gate.decide(player.getUniqueId(), serverName);
        if (decision.outcome() == ConnectGate.Outcome.ALLOW) {
            return;
        }

        ProxySettings current = settings.get();
        Optional<RegisteredServer> fallback = redirect(player, decision);
        if (fallback.isPresent()) {
            String fallbackName = fallback.get().getServerInfo().getName();
            event.setResult(ServerPreConnectEvent.ServerResult.allowed(fallback.get()));
            if (decision.outcome() == ConnectGate.Outcome.BANNED) {
                Map<String, String> placeholders = Map.of("time", ProxyText.timeLeft(decision.remainingMs()),
                        "server", fallbackName);
                player.showTitle(Title.title(ProxyText.render(current.titleBanned(), placeholders),
                        ProxyText.render(current.subtitleBanned(), placeholders), TITLE_TIMES));
                player.sendMessage(ProxyText.render(current.redirected(), placeholders));
            } else {
                player.sendMessage(ProxyText.render(current.unavailable()));
            }
            log.debug("Sent " + player.getUsername() + " to " + fallbackName + " instead of " + serverName + " ("
                    + decision.outcome() + ")");
            return;
        }

        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        Component chat;
        Title title = null;
        if (decision.outcome() == ConnectGate.Outcome.BANNED) {
            Map<String, String> placeholders = Map.of("time", ProxyText.timeLeft(decision.remainingMs()));
            chat = ProxyText.render(current.chatBanned(), placeholders);
            title = Title.title(ProxyText.render(current.titleBanned(), placeholders),
                    ProxyText.render(current.subtitleBanned(), placeholders), TITLE_TIMES);
            log.debug("Refused " + player.getUsername() + " on " + serverName + ": banned for another "
                    + placeholders.get("time"));
        } else {
            chat = ProxyText.render(current.unavailable());
            log.debug("Refused " + player.getUsername() + " on " + serverName + ": the ban list is unavailable");
        }

        if (player.getCurrentServer().isEmpty()) {
            // The initial connection: there is no server to stay on, and a denied initial
            // connection would otherwise leave the player with a generic error.
            player.disconnect(chat);
            return;
        }
        if (title != null) {
            player.showTitle(title);
        }
        player.sendMessage(chat);
    }

    /**
     * The redirect-server, unless none is set, it is not registered, or the player is already
     * on it (then the connection is simply refused and they stay there).
     */
    private Optional<RegisteredServer> redirect(Player player, ConnectGate.Decision decision) {
        Optional<String> name = gate.redirectTarget(decision);
        if (name.isEmpty()) {
            return Optional.empty();
        }
        Optional<RegisteredServer> server = servers.apply(name.get());
        if (server.isEmpty()) {
            if (!name.get().equals(lastMissingRedirect)) {
                lastMissingRedirect = name.get();
                log.warn("redirect-server '" + name.get() + "' is not a server in velocity.toml; banned players "
                        + "are refused instead");
            }
            return Optional.empty();
        }
        boolean alreadyThere = player.getCurrentServer()
                .map(connection -> connection.getServerInfo().getName().equalsIgnoreCase(name.get()))
                .orElse(false);
        return alreadyThere ? Optional.empty() : server;
    }
}
