package sh.pcx.hardcoreban.bukkit.listener;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import sh.pcx.hardcoreban.bukkit.Enforcement;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.service.BanService;

/** Login, join and death handling. */
public final class PlayerListener implements Listener {

    private final HardcoreBanPlugin plugin;
    private final Enforcement enforcement;

    public PlayerListener(HardcoreBanPlugin plugin, Enforcement enforcement) {
        this.plugin = plugin;
        this.enforcement = enforcement;
    }

    /**
     * Refuses banned players before they join. Runs on a login thread and only reads the
     * in-memory cache, so it never waits for the database. 1.1.x let banned players join and
     * kicked them afterwards.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        BanService.Verdict verdict = plugin.service().check(event.getUniqueId());
        switch (verdict.access()) {
            case BANNED -> {
                Ban ban = verdict.ban();
                plugin.text().disallow(event, AsyncPlayerPreLoginEvent.Result.KICK_BANNED,
                        plugin.messages().get("join-banned"), enforcement.banPlaceholders(ban));
                plugin.log().debug("Refused " + event.getName() + ": hardcore-banned");
            }
            case UNAVAILABLE -> {
                plugin.text().disallow(event, AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                        plugin.messages().get("database-unavailable"), java.util.Map.of());
                plugin.log().debug("Refused " + event.getName() + ": the ban list is unknown (fail-closed)");
            }
            case ALLOWED -> {
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        enforcement.onJoin(event.getPlayer());
        plugin.displays().start(event.getPlayer());
    }

    /**
     * MONITOR so the ban follows the final outcome of the death (Paper lets plugins cancel it).
     * The ban is recorded here; the kick runs on a later tick.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        enforcement.onDeath(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        enforcement.onRespawn(event.getPlayer());
    }
}
