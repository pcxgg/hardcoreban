package sh.pcx.hardcoreban.bukkit;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreBanEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreUnbanEvent;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathInfo;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/**
 * What a ban does to a player in the game: the death ban, kicking, restoring the game mode,
 * and reacting to bans that end or appear elsewhere. Every method documents the thread it
 * expects; the BanService callbacks arrive on the storage thread and hop to the right one.
 */
public final class Enforcement implements BanService.Listener {

    public static final String BYPASS_PERMISSION = "hardcoreban.bypass";

    private final HardcoreBanPlugin plugin;

    Enforcement(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
    }

    private BanService service() {
        return plugin.service();
    }

    // ------------------------------------------------------------------ deaths

    /**
     * Records a hardcore death ban and schedules the kick. Call from the PlayerDeathEvent
     * (the player's own thread). The kick never happens inside the event: it runs on a later
     * tick on the player's entity scheduler.
     */
    public void onDeath(Player player) {
        PaperSettings settings = plugin.settings();
        String world = player.getWorld().getName();
        if (!settings.worlds().matches(world)) {
            plugin.log().debug(player.getName() + " died in " + world + ", which is not a hardcore world");
            return;
        }
        if (player.hasPermission(BYPASS_PERMISSION)) {
            plugin.log().debug(player.getName() + " died in " + world + " but has " + BYPASS_PERMISSION);
            return;
        }

        BanService service = service();
        long now = service.now();
        DeathCauses.Death death = DeathCauses.of(player);
        Location location = player.getLocation();
        DeathInfo info = new DeathInfo(death.cause(), world, location.getX(), location.getY(), location.getZ());
        Ban proposed = new Ban(player.getUniqueId(), player.getName(), now, settings.banDuration().expiryFrom(now),
                BanSource.DEATH, BanMode.BAN, 0, null, "death", info);

        Optional<Ban> issued = issue(player, proposed);
        if (issued.isEmpty()) {
            plugin.log().debug("The hardcore ban of " + player.getName() + " was cancelled by another plugin");
            return;
        }
        Ban ban = issued.get();
        plugin.log().info(player.getName() + " died in " + world + " (" + death.cause() + ") and is banned for "
                + DurationFormatter.format(ban.durationMillis()));

        // Player data is only written once the cache holds the database's copy; writing a
        // blank record while the database is unreachable would overwrite the real one.
        if (service.isKnown()) {
            PlayerStats before = service.stats(player.getUniqueId()).orElse(null);
            long survived = before == null ? 0 : before.currentSurvivalMs(now);
            // Whether this plugin or the server's own hardcore mode puts the player into
            // spectator, the plugin owns that state now and restores it when the ban ends.
            service.updateStats(player.getUniqueId(), player.getName(),
                    stats -> stats.withDeath(now, death.cause()).withBanCounted().withPluginSpectator(true));
            service.recordDeath(new DeathRecord(player.getUniqueId(), player.getName(), now, info,
                    death.category(), death.killerName(), death.killer() == null ? null : death.killer().getUniqueId(),
                    false, -1, true, false, survived));
        } else {
            plugin.log().warn("The ban of " + player.getName() + " is enforced, but their player record could not "
                    + "be updated because the ban database has not been read yet");
        }

        plugin.text().send(player, plugin.messages().get("death-ban"),
                Messages.placeholders("time", DurationFormatter.format(ban.durationMillis())));
        if (settings.setSpectator()) {
            player.setGameMode(GameMode.SPECTATOR);
        }
        long delay = settings.setSpectator() ? settings.kickDelayTicks() : 1;
        // The same task doubles as the retired callback: Paper keeps a dead player's entity
        // scheduler and retires it only when the player leaves (then the task does nothing),
        // but some implementations treat a dead entity as retired while the player is still
        // connected, and the player must be kicked either way.
        Runnable kick = () -> kickAfterDeath(player);
        plugin.scheduler().runForEntityLater(player, kick, kick, delay);
    }

    /** Entity thread. The ban may have been lifted during the delay. */
    private void kickAfterDeath(Player player) {
        if (!player.isOnline()) {
            return;
        }
        BanService.Verdict verdict = service().check(player.getUniqueId());
        if (verdict.access() == BanService.Access.BANNED) {
            plugin.text().kick(player, plugin.messages().get("kick-message"), banPlaceholders(verdict.ban()));
        } else {
            restoreIfNeeded(player);
        }
    }

    // ------------------------------------------------------------------ bans and pardons

    /**
     * Fires {@link PlayerHardcoreBanEvent} and, unless cancelled, makes the ban active. Call on
     * the thread of {@code online} if given, otherwise the global thread.
     *
     * @param online the banned player when online, else null
     * @return the ban as issued, empty when another plugin cancelled it
     */
    public Optional<Ban> issue(Player online, Ban proposed) {
        PlayerHardcoreBanEvent event = new PlayerHardcoreBanEvent(online, proposed);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return Optional.empty();
        }
        Ban ban = event.getBan();
        service().ban(ban);
        return Optional.of(ban);
    }

    /** Kicks {@code player} for an admin ban. Any thread; the kick runs on the entity thread. */
    public void kickForAdminBan(Player player, Ban ban) {
        plugin.scheduler().runForEntity(player, () -> {
            if (player.isOnline() && service().check(player.getUniqueId()).access() == BanService.Access.BANNED) {
                plugin.text().kick(player, plugin.messages().get("admin-ban-kick"), banPlaceholders(ban));
            }
        }, null);
    }

    /**
     * Lifts the player's ban as an admin pardon and fires {@link PlayerHardcoreUnbanEvent}.
     * Call on the global thread (or the command sender's thread).
     *
     * @return the lifted ban, empty when the player was not banned
     */
    public Optional<Ban> pardon(UUID uuid, String by, String reason) {
        Optional<Ban> lifted = service().unban(uuid, LiftType.PARDONED, by, reason);
        lifted.ifPresent(ban -> {
            Bukkit.getPluginManager().callEvent(new PlayerHardcoreUnbanEvent(ban, LiftType.PARDONED, by, reason, false));
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                plugin.scheduler().runForEntity(player, () -> restoreIfNeeded(player), null);
            }
        });
        return lifted;
    }

    // ------------------------------------------------------------------ joins and restores

    /** PlayerJoinEvent (the player's thread). */
    public void onJoin(Player player) {
        BanService service = service();
        if (service.isKnown()) {
            long now = service.now();
            service.updateStats(player.getUniqueId(), player.getName(), stats -> stats.withFirstJoin(now));
        }
        BanService.Verdict verdict = service.check(player.getUniqueId());
        if (verdict.access() == BanService.Access.BANNED) {
            // Banned between pre-login and join (for example on another server).
            Ban ban = verdict.ban();
            plugin.scheduler().runForEntity(player, () -> {
                if (player.isOnline()) {
                    plugin.text().kick(player, plugin.messages().get("join-banned"), banPlaceholders(ban));
                }
            }, null);
            return;
        }
        restoreIfNeeded(player);
    }

    /**
     * Gives the player their game mode back if this plugin put them into spectator and their
     * ban is over. Players who are in spectator for any other reason are left alone. Call on
     * the player's entity thread.
     */
    public void restoreIfNeeded(Player player) {
        BanService service = service();
        UUID uuid = player.getUniqueId();
        PlayerStats stats = service.stats(uuid).orElse(null);
        if (stats == null || !stats.pluginSpectator() || service.activeBan(uuid).isPresent()) {
            return;
        }
        if (player.getGameMode() == GameMode.SPECTATOR) {
            GameMode mode = GameMode.valueOf(plugin.settings().resetGameMode());
            player.setGameMode(mode);
            plugin.text().send(player, plugin.messages().get("gamemode-reset"),
                    Messages.placeholders("gamemode", mode.name().toLowerCase(Locale.ROOT)));
            plugin.log().info("Restored " + player.getName() + " to " + mode.name().toLowerCase(Locale.ROOT)
                    + " after their hardcore ban");
        }
        service.updateStats(uuid, player.getName(), s -> s.withPluginSpectator(false));
    }

    // ------------------------------------------------------------------ BanService.Listener

    /** Storage thread: a ban expired or was removed by another server. */
    @Override
    public void banLifted(Ban ban, LiftType type, boolean remote) {
        plugin.scheduler().runGlobal(() -> {
            plugin.log().debug("The hardcore ban of " + ban.name() + " ended (" + type + (remote ? ", remote" : "")
                    + ")");
            Bukkit.getPluginManager().callEvent(new PlayerHardcoreUnbanEvent(ban, type, null, null, remote));
            Player player = Bukkit.getPlayer(ban.uuid());
            if (player != null) {
                plugin.scheduler().runForEntity(player, () -> restoreIfNeeded(player), null);
            }
        });
    }

    /** Storage thread: another server banned a player; kick them if they are here. */
    @Override
    public void banDiscovered(Ban ban) {
        if (!ban.keepsOut()) {
            return;
        }
        plugin.scheduler().runGlobal(() -> {
            Player player = Bukkit.getPlayer(ban.uuid());
            if (player == null) {
                return;
            }
            plugin.scheduler().runForEntity(player, () -> {
                if (player.isOnline() && service().check(player.getUniqueId()).access() == BanService.Access.BANNED) {
                    plugin.text().kick(player, plugin.messages().get("join-banned"), banPlaceholders(ban));
                }
            }, null);
        });
    }

    // ------------------------------------------------------------------ helpers

    /** time (left), reason, by, source. */
    public Map<String, String> banPlaceholders(Ban ban) {
        return Messages.placeholders(
                "time", DurationFormatter.format(ban.remainingMillis(service().now())),
                "reason", ban.reason() == null ? "-" : ban.reason(),
                "by", ban.bannedBy() == null ? "-" : ban.bannedBy(),
                "source", sourceName(ban.source()));
    }

    static String sourceName(BanSource source) {
        return source.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
