package sh.pcx.hardcoreban.velocity;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.service.PluginLog;

/** Refuses connections of banned players to the hardcore servers. */
public final class ServerConnectListener {

    private static final Title.Times TITLE_TIMES =
            Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(3000), Duration.ofMillis(500));

    private final ConnectGate gate;
    private final Supplier<ProxySettings> settings;
    private final PluginLog log;

    public ServerConnectListener(ConnectGate gate, Supplier<ProxySettings> settings, PluginLog log) {
        this.gate = gate;
        this.settings = settings;
        this.log = log;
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

        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        ProxySettings current = settings.get();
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
}
