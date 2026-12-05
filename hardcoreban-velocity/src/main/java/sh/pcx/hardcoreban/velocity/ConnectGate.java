package sh.pcx.hardcoreban.velocity;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.service.BanService;

/**
 * Decides whether a player may connect to a backend server. Proxy-independent so it can be
 * tested without Velocity. Never blocks: it only reads the {@link BanService} cache.
 */
public final class ConnectGate {

    public enum Outcome {
        /** Not a hardcore server, or the player is not banned. */
        ALLOW,
        /** The player has an active ban that keeps them out. */
        BANNED,
        /** The ban list is unknown and fail-closed is on. */
        UNAVAILABLE
    }

    /**
     * @param ban         the ban when {@code outcome} is BANNED, else null
     * @param remainingMs time left on that ban on the database clock, else 0
     */
    public record Decision(Outcome outcome, Ban ban, long remainingMs) {

        static final Decision ALLOW = new Decision(Outcome.ALLOW, null, 0);
    }

    private final Supplier<ProxySettings> settings;
    private final Supplier<BanService> service;

    /**
     * @param service null while the proxy enforces nothing (storage type none)
     */
    public ConnectGate(Supplier<ProxySettings> settings, Supplier<BanService> service) {
        this.settings = settings;
        this.service = service;
    }

    /**
     * Where a player who may not connect is sent instead (redirect-server), if anywhere. Only
     * for a refused connection; spectator-mode bans are always let through.
     */
    public Optional<String> redirectTarget(Decision decision) {
        ProxySettings current = settings.get();
        if (decision.outcome() == Outcome.ALLOW || current == null || current.redirectServer().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(current.redirectServer());
    }

    /**
     * @param serverName the server the player is about to be sent to, i.e. the server in the
     *                   connect event's current result (another plugin may have changed it)
     */
    public Decision decide(UUID player, String serverName) {
        ProxySettings current = settings.get();
        BanService bans = service.get();
        if (bans == null || current == null || !current.isHardcoreServer(serverName)) {
            return Decision.ALLOW;
        }
        BanService.Verdict verdict = bans.check(player);
        return switch (verdict.access()) {
            case ALLOWED -> Decision.ALLOW;
            case UNAVAILABLE -> new Decision(Outcome.UNAVAILABLE, null, 0);
            case BANNED -> new Decision(Outcome.BANNED, verdict.ban(),
                    verdict.ban().remainingMillis(bans.now()));
        };
    }
}
