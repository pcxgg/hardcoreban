package sh.pcx.hardcoreban.bukkit;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreBanEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreLifeLostEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreReviveEvent;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreUnbanEvent;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.config.SpectatorSettings;
import sh.pcx.hardcoreban.common.config.WebhookSettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathInfo;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.rules.DeathRules;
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
    /** Players who lost a life (not their last) and have not respawned yet. */
    private final Set<UUID> respawnRestore = ConcurrentHashMap.newKeySet();
    private final CommandHooks hooks;

    Enforcement(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
        this.hooks = new CommandHooks(plugin);
    }

    private BanService service() {
        return plugin.service();
    }

    // ------------------------------------------------------------------ deaths

    /**
     * Counts a death in a hardcore world: costs a life or bans, as the death rules decide, and
     * schedules the kick. Call from the PlayerDeathEvent (the player's own thread). The kick
     * never happens inside the event: it runs on a later tick on the player's entity scheduler.
     */
    public void onDeath(Player player) {
        count(player, DeathCauses.of(player), false);
    }

    /**
     * Counts a quit while in combat as a death. Call from the PlayerQuitEvent (the player's own
     * thread). Nobody is kicked or put into spectator: the player is already leaving.
     */
    public void onCombatLog(Player player, CombatTracker.Tag tag) {
        count(player, DeathCauses.combatLog(tag), true);
    }

    /** The highest-priority rank {@code player} holds, or null. Player's thread. */
    public RankSettings rankOf(Player player) {
        return DeathRules.rank(plugin.settings().ranks(), player::hasPermission);
    }

    /** Whether deaths of {@code player} where they are now can count at all. Player's thread. */
    public boolean deathsCount(Player player) {
        return plugin.settings().worlds().matches(player.getWorld().getName())
                && !player.hasPermission(BYPASS_PERMISSION);
    }

    private void count(Player player, DeathCauses.Death death, boolean combatLog) {
        PaperSettings settings = plugin.settings();
        String world = player.getWorld().getName();
        String what = combatLog ? " left while in combat in " : " died in ";
        if (!settings.worlds().matches(world)) {
            plugin.log().debug(player.getName() + what + world + ", which is not a hardcore world");
            return;
        }
        if (player.hasPermission(BYPASS_PERMISSION)) {
            plugin.log().debug(player.getName() + what + world + " but has " + BYPASS_PERMISSION);
            return;
        }

        BanService service = service();
        UUID uuid = player.getUniqueId();
        long now = service.now();
        RankSettings rank = rankOf(player);
        // Player data is only used and written once the cache holds the database's copy;
        // writing a blank record while the database is unreachable would overwrite the real
        // one. Until then a counted death bans at level 1, whatever lives the player has.
        boolean known = service.isKnown();
        PlayerStats before = known ? service.stats(uuid).orElseGet(() -> PlayerStats.empty(uuid, player.getName()))
                : PlayerStats.empty(uuid, player.getName());
        DeathRules.Outcome outcome = DeathRules.decide(settings, rank, before, death.category(), death.cause(), now);
        if (!known && outcome.counted() && !outcome.banned()) {
            outcome = new DeathRules.Outcome(DeathRules.Result.BANNED, before, -1,
                    DeathRules.banDuration(settings, rank, 1), 0);
        }

        switch (outcome.result()) {
            case CAUSE_IGNORED -> plugin.log().debug(player.getName() + what + world + " (" + death.category()
                    + "), which death-causes does not count");
            case GRACE -> {
                long left = DeathRules.graceLeftMs(settings, before, now);
                plugin.log().debug(player.getName() + what + world + " during their grace period");
                if (!combatLog) {
                    plugin.text().send(player, plugin.messages().get("grace-death"),
                            Messages.placeholders("time", plugin.messages().duration(left)));
                }
            }
            case LIFE_LOST -> lifeLost(player, death, combatLog, outcome, rank, now, world);
            case BANNED -> deathBan(player, death, combatLog, outcome, now, world, known);
        }
    }

    private void lifeLost(Player player, DeathCauses.Death death, boolean combatLog, DeathRules.Outcome outcome,
                          RankSettings rank, long now, String world) {
        BanService service = service();
        PlayerStats before = service.stats(player.getUniqueId()).orElse(null);
        service.updateStats(player.getUniqueId(), player.getName(), current -> outcome.stats());
        Bukkit.getPluginManager().callEvent(
                new PlayerHardcoreLifeLostEvent(player, outcome.livesLeft(), false, combatLog));
        plugin.log().info(player.getName() + (combatLog ? " left while in combat in " : " died in ") + world
                + " (" + death.cause() + ") and has " + outcome.livesLeft() + " lives left");
        recordDeath(player, death, combatLog, outcome, before, now);
        lifeLostHook(player, death, outcome.livesLeft(), rank, world);
        if (plugin.settings().effects().lightningOnLifeLost()) {
            strikeLightning(player);
        }
        if (combatLog) {
            return;
        }
        int max = DeathRules.maxLives(plugin.settings().lives(), rank);
        plugin.text().send(player, plugin.messages().get(outcome.livesLeft() == 1 ? "last-life" : "life-lost"),
                Messages.placeholders("lives", String.valueOf(outcome.livesLeft()), "max", String.valueOf(max)));
        // On a server in vanilla hardcore mode the respawn puts the player into spectator; a
        // life that remains means they keep playing.
        respawnRestore.add(player.getUniqueId());
        plugin.displays().refreshSoon(player);
    }

    private void deathBan(Player player, DeathCauses.Death death, boolean combatLog, DeathRules.Outcome outcome,
                          long now, String world, boolean known) {
        PaperSettings settings = plugin.settings();
        BanService service = service();
        Location location = player.getLocation();
        DeathInfo info = new DeathInfo(death.cause(), world, location.getX(), location.getY(), location.getZ());
        BanMode mode = settings.spectatorMode().enabled() ? BanMode.SPECTATOR : BanMode.BAN;
        Ban proposed = new Ban(player.getUniqueId(), player.getName(), now, outcome.duration().expiryFrom(now),
                combatLog ? BanSource.COMBAT_LOG : BanSource.DEATH, mode, outcome.banLevel(), null,
                combatLog ? "combat log" : "death", info);

        if (settings.commandHooks().replaceBan()) {
            lastLifeLost(player, death, combatLog, outcome, world);
            replaceBan(player, death, combatLog, outcome, proposed, now, world, known);
            return;
        }
        Optional<Ban> issued = issue(player, proposed);
        if (issued.isEmpty()) {
            // A cancelled ban costs nothing: no life is lost and nothing is recorded.
            plugin.log().debug("The hardcore ban of " + player.getName() + " was cancelled by another plugin");
            return;
        }
        lastLifeLost(player, death, combatLog, outcome, world);
        Ban ban = issued.get();
        if (settings.effects().lightningOnBan()) {
            strikeLightning(player);
        }
        plugin.log().info(player.getName() + (combatLog ? " left while in combat in " : " died in ") + world
                + " (" + death.cause() + ") and is banned for " + DurationFormatter.format(ban.durationMillis())
                + (ban.banLevel() > 0 ? " (ban level " + ban.banLevel() + ")" : "")
                + (ban.mode() == BanMode.SPECTATOR ? " as a spectator" : ""));
        boolean spectatorBan = ban.mode() == BanMode.SPECTATOR;

        if (known) {
            PlayerStats before = service.stats(player.getUniqueId()).orElse(null);
            // Whether this plugin or the server's own hardcore mode puts the player into
            // spectator, the plugin owns that state now and restores it when the ban ends.
            // A combat logger left in their own game mode and has nothing to restore, unless
            // they serve the ban as a spectator: they become one when they return.
            service.updateStats(player.getUniqueId(), player.getName(), current -> outcome.stats()
                    .withPluginSpectator(!combatLog || spectatorBan || current.pluginSpectator())
                    .withReturnPending(true));
            recordDeath(player, death, combatLog, outcome, before, now);
        } else {
            plugin.log().warn("The ban of " + player.getName() + " is enforced, but their player record could not "
                    + "be updated because the ban database has not been read yet");
        }
        if (combatLog) {
            return;
        }
        if (spectatorBan) {
            // Stays online; the ban's end (or a pardon or revive) puts them back into the game.
            plugin.text().send(player, plugin.messages().get("spectator-death"),
                    Messages.placeholders("time", plugin.messages().duration(ban.durationMillis())));
            player.setGameMode(GameMode.SPECTATOR);
            return;
        }

        plugin.text().send(player, plugin.messages().get("death-ban"),
                Messages.placeholders("time", plugin.messages().duration(ban.durationMillis())));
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

    /** The life-lost event and hook for a banning death that took the last life. */
    private void lastLifeLost(Player player, DeathCauses.Death death, boolean combatLog, DeathRules.Outcome outcome,
                              String world) {
        if (outcome.livesLeft() == 0) {
            Bukkit.getPluginManager().callEvent(new PlayerHardcoreLifeLostEvent(player, 0, true, combatLog));
            lifeLostHook(player, death, 0, rankOf(player), world);
        }
    }

    /**
     * command-hooks.replace-ban: the death is counted as a ban (lives, ban level, statistics)
     * but the configured commands are run in place of a HardcoreBan ban. Nobody is kicked or
     * put into spectator by this plugin. Player's thread.
     */
    private void replaceBan(Player player, DeathCauses.Death death, boolean combatLog, DeathRules.Outcome outcome,
                            Ban proposed, long now, String world, boolean known) {
        BanService service = service();
        hooks.run("replace-ban", plugin.settings().commandHooks().replaceCommands(), banValues(proposed, null, null));
        plugin.log().info(player.getName() + (combatLog ? " left while in combat in " : " died in ") + world
                + " (" + death.cause() + "); the ban was replaced by the command-hooks.replace-ban commands");
        if (known) {
            PlayerStats before = service.stats(player.getUniqueId()).orElse(null);
            service.updateStats(player.getUniqueId(), player.getName(), current -> outcome.stats());
            recordDeath(player, death, combatLog, outcome, before, now);
        }
        if (plugin.settings().effects().lightningOnBan()) {
            strikeLightning(player);
        }
    }

    /** command-hooks.on-life-lost. */
    private void lifeLostHook(Player player, DeathCauses.Death death, int livesLeft, RankSettings rank, String world) {
        List<String> commands = plugin.settings().commandHooks().onLifeLost();
        if (commands.isEmpty()) {
            return;
        }
        hooks.run("on-life-lost", commands, Messages.placeholders(
                "player", player.getName(),
                "uuid", player.getUniqueId().toString(),
                "lives", String.valueOf(livesLeft),
                "max", String.valueOf(DeathRules.maxLives(plugin.settings().lives(), rank)),
                "cause", causeName(death.cause()),
                "world", world));
    }

    /**
     * Harmless lightning (no damage, no fire) where the player is. Player's thread, which owns
     * the region they stand in.
     */
    private void strikeLightning(Player player) {
        try {
            player.getWorld().strikeLightningEffect(player.getLocation());
        } catch (RuntimeException e) {
            plugin.log().debug("Could not strike lightning at " + player.getName() + ": " + e);
        }
    }

    /**
     * Appends the death to the deaths table and, when the killer may gain a life for it, asks
     * the database for the same-victim cooldown first; the row records whether they did.
     */
    private void recordDeath(Player player, DeathCauses.Death death, boolean combatLog, DeathRules.Outcome outcome,
                             PlayerStats before, long now) {
        BanService service = service();
        Location location = player.getLocation();
        DeathInfo info = new DeathInfo(death.cause(), player.getWorld().getName(), location.getX(), location.getY(),
                location.getZ());
        long survived = before == null ? 0 : before.currentSurvivalMs(now);
        UUID killer = death.killer();
        PaperSettings settings = plugin.settings();
        Function<Boolean, DeathRecord> record = rewarded -> new DeathRecord(player.getUniqueId(),
                player.getName(), now, info, death.category(), death.killerName(), killer, rewarded,
                outcome.livesLeft(), outcome.banned(), combatLog, survived);

        boolean mayReward = settings.lives().enabled() && settings.killerReward().enabled() && killer != null
                && !killer.equals(player.getUniqueId());
        if (!mayReward) {
            service.recordDeath(record.apply(false));
            return;
        }
        // The killer's rank is read now, on this thread; the reward is applied once the
        // cooldown is known.
        Player killerPlayer = Bukkit.getPlayer(killer);
        RankSettings killerRank = killerPlayer == null ? null : rankOf(killerPlayer);
        service.lastKillerReward(killer, player.getUniqueId()).whenComplete((last, error) -> {
            boolean rewarded = false;
            long cooldown = settings.killerReward().cooldownMs();
            if (error != null) {
                plugin.log().warn("Could not check the killer reward of " + death.killerName() + ": "
                        + error.getMessage());
            } else if ((cooldown <= 0 || last <= 0 || now - last >= cooldown) && service.isKnown()) {
                PlayerStats[] after = new PlayerStats[1];
                PlayerStats[] previous = new PlayerStats[1];
                service.updateStats(killer, death.killerName(), current -> {
                    previous[0] = current;
                    after[0] = DeathRules.rewardKiller(settings, killerRank, current, now);
                    return after[0];
                });
                rewarded = after[0] != previous[0];
                if (rewarded) {
                    notifyKiller(killer, player.getName(), after[0], killerRank);
                }
            } else {
                plugin.log().debug(death.killerName() + " killed " + player.getName()
                        + " again within the killer-reward cooldown");
            }
            service.recordDeath(record.apply(rewarded));
        });
    }

    private void notifyKiller(UUID killer, String victim, PlayerStats stats, RankSettings rank) {
        PaperSettings settings = plugin.settings();
        String lives = String.valueOf(DeathRules.lives(settings, rank, stats));
        String max = String.valueOf(DeathRules.maxLives(settings.lives(), rank));
        plugin.log().info(stats.name() + " gained a life for killing " + victim + " (" + lives + " of " + max + ")");
        plugin.scheduler().runGlobal(() -> {
            Player player = Bukkit.getPlayer(killer);
            if (player != null) {
                plugin.scheduler().runForEntity(player, () -> plugin.text().send(player,
                        plugin.messages().get("killer-reward"),
                        Messages.placeholders("player", victim, "lives", lives, "max", max)), null);
            }
        });
    }

    /**
     * PlayerRespawnEvent (the player's thread): a player who lost a life but not their last
     * one, or whose ban ended while they were still dead, gets their game mode back if the
     * server's hardcore mode made them a spectator.
     */
    public void onRespawn(Player player) {
        Optional<Ban> active = service().activeBan(player.getUniqueId());
        if (active.isPresent() && active.get().mode() == BanMode.SPECTATOR) {
            // Respawning must not end the spectator time, on servers without vanilla hardcore too.
            respawnRestore.remove(player.getUniqueId());
            plugin.scheduler().runForEntityLater(player, () -> {
                if (player.isOnline() && isSpectatorBanned(player)) {
                    player.setGameMode(GameMode.SPECTATOR);
                }
            }, null, 1);
            return;
        }
        if (active.isEmpty() && service().stats(player.getUniqueId()).map(PlayerStats::pluginSpectator)
                .orElse(false)) {
            // The ban is over but the player was still dead (they came back to the death screen,
            // or the ban ended while they were on it), so restoreIfNeeded waited for this
            // respawn. The server switches a hardcore respawn to spectator after this event.
            respawnRestore.remove(player.getUniqueId());
            plugin.scheduler().runForEntityLater(player, () -> {
                if (player.isOnline()) {
                    restoreIfNeeded(player);
                    checkReturn(player);
                }
            }, null, 1);
            return;
        }
        if (!respawnRestore.remove(player.getUniqueId())) {
            return;
        }
        // The server switches a hardcore respawn to spectator after the respawn event.
        plugin.scheduler().runForEntityLater(player, () -> {
            if (player.isOnline() && player.getGameMode() == GameMode.SPECTATOR
                    && service().activeBan(player.getUniqueId()).isEmpty()) {
                player.setGameMode(GameMode.valueOf(plugin.settings().resetGameMode()));
            }
        }, null, 1);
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
        BanService service = service();
        service.ban(ban);
        if (service.isKnown()) {
            // Marks the player's next return to the game (see checkReturn).
            service.updateStats(ban.uuid(), ban.name(), stats -> stats.withReturnPending(true));
        }
        webhook(WebhookSettings.Event.BAN, ban, ban.bannedBy(), ban.reason());
        hooks.run("on-ban", plugin.settings().commandHooks().onBan(), banValues(ban, ban.bannedBy(), ban.reason()));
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
        return lift(uuid, LiftType.PARDONED, by, reason);
    }

    /**
     * Revives a banned player: fires {@link PlayerHardcoreReviveEvent} and, unless it is
     * cancelled, lifts the ban as REVIVED (the history records {@code reviverName}) and fires
     * {@link PlayerHardcoreUnbanEvent}. The player keeps the lives they were given with the ban.
     * Call on the reviver's thread (see {@link sh.pcx.hardcoreban.bukkit.platform.Scheduler#runFor}).
     *
     * @param reviver  the reviving player, null for the console
     * @param itemUsed whether the revive costs a revive item
     * @return whether the player was revived, or why not
     */
    public RevivedResult revive(Ban ban, String reviverName, Player reviver, boolean itemUsed, String reason) {
        PlayerHardcoreReviveEvent event = new PlayerHardcoreReviveEvent(ban, reviverName, reviver, itemUsed, reason);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return RevivedResult.CANCELLED;
        }
        Optional<Ban> lifted = lift(ban.uuid(), LiftType.REVIVED, reviverName, reason);
        if (lifted.isEmpty()) {
            return RevivedResult.NOT_BANNED;
        }
        plugin.log().info(reviverName + " revived " + ban.name() + (itemUsed ? " with a revive item" : "")
                + (reason == null ? "" : " (" + reason + ")"));
        hooks.run("on-revive", plugin.settings().commandHooks().onRevive(), banValues(ban, reviverName, reason));
        Player player = Bukkit.getPlayer(ban.uuid());
        if (player != null) {
            plugin.scheduler().runForEntity(player, () -> plugin.text().send(player,
                    plugin.messages().get("revived-by"), Messages.placeholders("by", reviverName)), null);
        }
        return RevivedResult.REVIVED;
    }

    public enum RevivedResult { REVIVED, CANCELLED, NOT_BANNED }

    private Optional<Ban> lift(UUID uuid, LiftType type, String by, String reason) {
        Optional<Ban> lifted = service().unban(uuid, type, by, reason);
        lifted.ifPresent(ban -> {
            webhook(type == LiftType.REVIVED ? WebhookSettings.Event.REVIVE : WebhookSettings.Event.UNBAN,
                    ban, by, reason);
            Bukkit.getPluginManager().callEvent(new PlayerHardcoreUnbanEvent(ban, type, by, reason, false));
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                plugin.scheduler().runForEntity(player, () -> afterBan(player), null);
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
            RankSettings rank = rankOf(player);
            PaperSettings settings = plugin.settings();
            service.updateStats(player.getUniqueId(), player.getName(), stats -> {
                PlayerStats joined = DeathRules.regenerate(settings, rank, stats.withFirstJoin(now), now);
                // The first life starts at the first join; survival times are measured from it.
                return joined.lifeStartedAt() > 0 ? joined : joined.withLifeStartedAt(now);
            });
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
        Optional<Ban> active = service.activeBan(player.getUniqueId());
        if (active.isPresent() && active.get().mode() == BanMode.SPECTATOR) {
            // Spectator mode survives a relog: back into spectator until the time is up.
            enterSpectator(player, active.get(), "spectator-join");
            return;
        }
        afterBan(player);
    }

    /** Restores the game mode and handles the first return once a ban is over. Entity thread. */
    private void afterBan(Player player) {
        restoreIfNeeded(player);
        checkReturn(player);
    }

    /**
     * The player is back in the game for the first time since a ban ended (they joined after it,
     * or it ended while they were online): their next life starts now. Entity thread.
     */
    void checkReturn(Player player) {
        BanService service = service();
        UUID uuid = player.getUniqueId();
        if (!player.isOnline() || !service.isKnown() || service.activeBan(uuid).isPresent()
                || !service.stats(uuid).map(PlayerStats::returnPending).orElse(false)) {
            return;
        }
        long now = service.now();
        service.updateStats(uuid, player.getName(), s -> s.withReturnPending(false).withLifeStartedAt(now));
        plugin.log().debug(player.getName() + " returned after a hardcore ban");
        hooks.run("on-return", plugin.settings().commandHooks().onReturn(), Messages.placeholders(
                "player", player.getName(), "uuid", uuid.toString()));
    }

    /** Whether the player has an active ban served as a spectator. Any thread. */
    public boolean isSpectatorBanned(Player player) {
        return service().activeBan(player.getUniqueId()).map(ban -> ban.mode() == BanMode.SPECTATOR).orElse(false);
    }

    /**
     * Puts a player with a spectator-mode ban into spectator and tells them how long it lasts.
     * Player's entity thread.
     */
    private void enterSpectator(Player player, Ban ban, String messageKey) {
        if (player.getGameMode() != GameMode.SPECTATOR) {
            player.setGameMode(GameMode.SPECTATOR);
        }
        plugin.text().send(player, plugin.messages().get(messageKey), banPlaceholders(ban));
        BanService service = service();
        if (service.isKnown() && !service.stats(player.getUniqueId()).map(PlayerStats::pluginSpectator).orElse(false)) {
            service.updateStats(player.getUniqueId(), player.getName(), s -> s.withPluginSpectator(true));
        }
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
        if (player.isDead()) {
            // Still on the death screen. On a server in hardcore mode the respawn makes the
            // player a spectator, whatever their game mode now, so the flag stays and
            // onRespawn restores them once they are alive.
            return;
        }
        if (player.getGameMode() != GameMode.SPECTATOR) {
            service.updateStats(uuid, player.getName(), s -> s.withPluginSpectator(false));
            return;
        }
        GameMode mode = GameMode.valueOf(plugin.settings().resetGameMode());
        Runnable restore = () -> {
            // The flag is only cleared once the player is back, so a player who leaves during
            // the teleport is restored on their next join.
            if (!player.isOnline() || service.activeBan(uuid).isPresent()
                    || !service.stats(uuid).map(PlayerStats::pluginSpectator).orElse(false)) {
                return;
            }
            service.updateStats(uuid, player.getName(), s -> s.withPluginSpectator(false));
            if (player.getGameMode() != GameMode.SPECTATOR) {
                return;
            }
            player.setGameMode(mode);
            plugin.text().send(player, plugin.messages().get("gamemode-reset"),
                    Messages.placeholders("gamemode", mode.name().toLowerCase(Locale.ROOT)));
            plugin.log().info("Restored " + player.getName() + " to " + mode.name().toLowerCase(Locale.ROOT)
                    + " after their hardcore ban");
        };
        Location target = plugin.settings().spectatorMode().enabled() && !player.isDead()
                ? restoreLocation(player, plugin.settings().spectatorMode()) : null;
        if (target == null) {
            restore.run();
        } else {
            // Moved first and switched over once there, so a survival player never falls or
            // stands inside a block while the chunk loads.
            plugin.platform().teleport(player, target, restore);
        }
    }

    /**
     * Where a spectator-mode player is put back into the game, null to leave them where they
     * are. Player's entity thread.
     */
    Location restoreLocation(Player player, SpectatorSettings spectator) {
        return switch (spectator.restoreAt()) {
            case STAY -> null;
            case DEATH -> {
                Location death = lastDeathLocation(player);
                yield death != null ? death : hardcoreSpawn(player);
            }
            case BED -> {
                Location bed = null;
                try {
                    bed = player.getRespawnLocation();
                } catch (RuntimeException e) {
                    plugin.log().debug("Could not read the respawn point of " + player.getName() + ": " + e);
                }
                yield bed != null ? bed : hardcoreSpawn(player);
            }
            case SPAWN -> hardcoreSpawn(player);
            case LOCATION -> {
                SpectatorSettings.Place place = spectator.location();
                World world = place == null ? null : Bukkit.getWorld(place.world());
                if (world == null) {
                    plugin.log().warn("spectator-mode.location names a world that is not loaded; using the spawn");
                    yield hardcoreSpawn(player);
                }
                yield new Location(world, place.x(), place.y(), place.z(), place.yaw(), place.pitch());
            }
        };
    }

    /** The player's last death point, null if unknown, in an unloaded world or in the void. */
    private Location lastDeathLocation(Player player) {
        Location death;
        try {
            death = player.getLastDeathLocation();
        } catch (RuntimeException e) {
            return null;
        }
        // isWorldLoaded first: getWorld() throws "World unloaded" once an unloaded world is gone.
        if (death == null || !death.isWorldLoaded() || death.getY() < death.getWorld().getMinHeight()) {
            return null;
        }
        return death;
    }

    /** The spawn of the first loaded hardcore world, else the main world's spawn. */
    private Location hardcoreSpawn(Player player) {
        for (String name : plugin.settings().worlds().worlds()) {
            World world = Bukkit.getWorld(name);
            if (world != null) {
                return world.getSpawnLocation();
            }
        }
        java.util.List<World> worlds = Bukkit.getWorlds();
        return worlds.isEmpty() ? player.getWorld().getSpawnLocation() : worlds.get(0).getSpawnLocation();
    }

    // ------------------------------------------------------------------ BanService.Listener

    /** Storage thread: a ban expired or was removed by another server. */
    @Override
    public void banLifted(Ban ban, LiftType type, boolean remote) {
        plugin.scheduler().runGlobal(() -> {
            plugin.log().debug("The hardcore ban of " + ban.name() + " ended (" + type + (remote ? ", remote" : "")
                    + ")");
            Bukkit.getPluginManager().callEvent(new PlayerHardcoreUnbanEvent(ban, type, null, null, remote));
            if (type == LiftType.EXPIRED && !remote) {
                webhook(WebhookSettings.Event.EXPIRE, ban, null, null);
            }
            Player player = Bukkit.getPlayer(ban.uuid());
            if (player != null) {
                plugin.scheduler().runForEntity(player, () -> afterBan(player), null);
            }
        });
    }

    /** Storage thread: another server banned a player; kick them if they are here. */
    @Override
    public void banDiscovered(Ban ban) {
        if (!ban.keepsOut()) {
            plugin.scheduler().runGlobal(() -> {
                Player player = Bukkit.getPlayer(ban.uuid());
                if (player != null) {
                    plugin.scheduler().runForEntity(player, () -> {
                        Optional<Ban> active = service().activeBan(player.getUniqueId());
                        if (player.isOnline() && active.isPresent() && active.get().mode() == BanMode.SPECTATOR) {
                            enterSpectator(player, active.get(), "spectator-join");
                        }
                    }, null);
                }
            });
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
                "time", plugin.messages().duration(ban.remainingMillis(service().now())),
                "reason", ban.reason() == null || ban.reason().isBlank()
                        ? plugin.text().plain(plugin.messages().get("reason-none"), Map.of()) : ban.reason(),
                "by", ban.bannedBy() == null || ban.bannedBy().isBlank()
                        ? plugin.text().plain(plugin.messages().get("by-unknown"), Map.of()) : ban.bannedBy(),
                "source", describe(ban));
    }

    /**
     * Whether the ban came from a death or a combat log rather than from a person: it then has
     * no reason, and its issuer is only a marker ("death", "combat log").
     */
    public static boolean automatic(Ban ban) {
        return ban.source() == BanSource.DEATH || ban.source() == BanSource.COMBAT_LOG;
    }

    /**
     * The ban's source in the configured language, marked when it is served as a spectator
     * (source-spectator): "death, spectator".
     */
    public String describe(Ban ban) {
        String source = sourceName(ban.source());
        return ban.mode() == BanMode.SPECTATOR
                ? plugin.text().plain(plugin.messages().get("source-spectator"), Messages.placeholders("source", source))
                : source;
    }

    /**
     * Queues the Discord webhook for {@code event}, if it is configured. Any thread.
     *
     * @param by     who issued or lifted the ban, may be null
     * @param reason the issue or lift reason, may be null
     */
    private void webhook(WebhookSettings.Event event, Ban ban, String by, String reason) {
        if (!plugin.settings().webhooks().sends(event)) {
            return;
        }
        plugin.webhook().send(plugin.settings().webhooks(), event, banValues(ban, by, reason));
    }

    /**
     * Values for webhook and command-hook placeholders: player, uuid, duration (and
     * duration_compact, "1d2h" instead of "1d 2h"), time (left),
     * reason, by, source, level, cause, world.
     */
    private Map<String, String> banValues(Ban ban, String by, String reason) {
        DeathInfo death = ban.death();
        return Messages.placeholders(
                "player", ban.name(),
                "uuid", ban.uuid().toString(),
                "duration", DurationFormatter.format(ban.durationMillis()),
                "duration_compact", DurationFormatter.compact(ban.durationMillis()),
                "time", DurationFormatter.format(ban.remainingMillis(service().now())),
                "reason", reason == null || reason.isBlank() ? "-" : reason,
                "by", by == null ? "-" : by,
                "source", describe(ban),
                "level", String.valueOf(ban.banLevel()),
                "cause", death == null ? "-" : causeName(death.cause()),
                "world", death == null ? "-" : death.world());
    }

    /** "alive", "banned" or "spectator" (messages status-*), for stats and placeholders. */
    public String statusName(Optional<Ban> ban) {
        String key = ban.isEmpty() ? "status-alive"
                : ban.get().mode() == BanMode.SPECTATOR ? "status-spectator" : "status-banned";
        return plugin.text().plain(plugin.messages().get(key), Map.of());
    }

    /**
     * A damage cause for players, in the configured language (cause-*): "LAVA" is cause-lava.
     * A cause without a message, such as one added by a newer server, is shown by its own name in
     * lower case ("NEW_CAUSE" as "new cause").
     */
    public String causeName(String cause) {
        if (cause == null) {
            return "-";
        }
        String name = cause.toLowerCase(Locale.ROOT);
        String key = "cause-" + name.replace('_', '-');
        return plugin.messages().has(key) ? plugin.text().plain(plugin.messages().get(key), Map.of())
                : name.replace('_', ' ');
    }

    /** What started a ban, in the configured language (source-*). */
    public String sourceName(BanSource source) {
        String key = "source-" + source.name().toLowerCase(Locale.ROOT).replace('_', '-');
        return plugin.messages().has(key) ? plugin.text().plain(plugin.messages().get(key), Map.of())
                : source.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
