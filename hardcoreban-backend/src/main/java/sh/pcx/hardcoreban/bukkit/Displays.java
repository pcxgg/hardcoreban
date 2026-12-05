package sh.pcx.hardcoreban.bukkit;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.bukkit.platform.BossBarHandle;
import sh.pcx.hardcoreban.common.config.DisplaySettings;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.rules.DeathRules;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/**
 * The action-bar lives counter, the boss bar for countdowns (spectator time, combat tag,
 * grace period) and the lives prefix in the player list. While any of them is switched on
 * ({@link #needed}), every online player has one refresh loop on their own entity scheduler, so
 * it is Folia-safe; the loop only reads the ban cache and the combat tracker and never writes.
 * With all of them off (the default) no loop runs at all. Settings and per-player preferences
 * are read on every refresh, so {@code /hardcoreban display} applies within one period; a
 * reload starts or ends the loops ({@link #settingsChanged}).
 */
public final class Displays {

    /** What the boss bar counts down, most important first. */
    enum Countdown { SPECTATOR, COMBAT, GRACE }

    /**
     * @param remainingMs time left, {@link Ban#PERMANENT} for a permanent spectator ban
     * @param progress    share of the countdown left, 0 to 1
     */
    record Shown(Countdown countdown, long remainingMs, float progress) {
    }

    private final class Session {
        final Player player;
        final BossBarHandle bar;
        /** What the player-list name was last set from; null while it is the plain name. */
        String listName;

        Session(Player player) {
            this.player = player;
            this.bar = plugin.text().bossBar(player);
        }
    }

    private final HardcoreBanPlugin plugin;
    private final ConcurrentHashMap<UUID, Session> sessions = new ConcurrentHashMap<>();

    Displays(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Whether anything can be drawn at all: the action bar (with lives), the boss bar, or the
     * lives prefix in the player list (with lives).
     */
    static boolean needed(PaperSettings settings) {
        boolean lives = settings.lives().enabled();
        return settings.displays().actionBar() && lives || settings.displays().bossBar()
                || settings.effects().livesInPlayerList() && lives;
    }

    /**
     * Starts the player's refresh loop, if any display is on. Player's entity thread (the join
     * event).
     */
    public void start(Player player) {
        if (!needed(plugin.settings())) {
            Session previous = sessions.remove(player.getUniqueId());
            if (previous != null) {
                hide(previous);
            }
            return;
        }
        Session session = new Session(player);
        Session previous = sessions.put(player.getUniqueId(), session);
        if (previous != null) {
            // Its loop ends at its next run, as it is no longer the player's session.
            hide(previous);
        }
        refresh(session);
    }

    /** Starts a loop for everyone already online who has none (enable while players are on). */
    void startForOnlinePlayers() {
        if (!needed(plugin.settings())) {
            return;
        }
        plugin.scheduler().runGlobal(() -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                plugin.scheduler().runForEntity(player, () -> {
                    if (player.isOnline() && !running(player.getUniqueId())) {
                        start(player);
                    }
                }, null);
            }
        });
    }

    /**
     * After a reload: starts the loops when a display was switched on. Loops that are no
     * longer needed end (and clear what they showed) at their next refresh.
     */
    void settingsChanged() {
        startForOnlinePlayers();
    }

    /** Redraws the player's displays now instead of at the next refresh. Any thread. */
    public void refreshSoon(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session != null && session.player == player) {
            plugin.scheduler().runForEntity(player, () -> draw(session), null);
        }
    }

    /** Hides every boss bar; called on disable. */
    void stop() {
        for (Session session : sessions.values()) {
            hide(session);
        }
        sessions.clear();
    }

    private void refresh(Session session) {
        Player player = session.player;
        if (!player.isOnline() || sessions.get(player.getUniqueId()) != session || !needed(plugin.settings())) {
            hide(session);
            sessions.remove(player.getUniqueId(), session);
            return;
        }
        draw(session);
        schedule(session, plugin.settings().displays().updateTicks());
    }

    private void schedule(Session session, long delay) {
        Player player = session.player;
        plugin.scheduler().runForEntityLater(player, () -> refresh(session), () -> {
            // Some servers retire a dead player's entity scheduler while they are still
            // connected; try again later until the player has really left.
            if (player.isOnline() && sessions.get(player.getUniqueId()) == session) {
                plugin.scheduler().runGlobalLater(() -> schedule(session, 1),
                        plugin.settings().displays().updateTicks());
            } else {
                sessions.remove(player.getUniqueId(), session);
            }
        }, delay);
    }

    /** Entity thread. */
    private void draw(Session session) {
        Player player = session.player;
        if (!player.isOnline()) {
            return;
        }
        PaperSettings settings = plugin.settings();
        DisplaySettings displays = settings.displays();
        BanService service = plugin.service();
        UUID uuid = player.getUniqueId();
        PlayerStats stats = service.stats(uuid).orElse(null);
        long now = service.now();
        Optional<Ban> ban = service.activeBan(uuid);

        if (displays.actionBar() && settings.lives().enabled() && wants(stats == null ? null : stats.actionBar())
                && ban.isEmpty() && plugin.enforcement().deathsCount(player)) {
            RankSettings rank = plugin.enforcement().rankOf(player);
            int lives = currentLives(settings, rank, stats, uuid, player.getName(), now);
            int max = DeathRules.maxLives(settings.lives(), rank);
            plugin.text().actionBar(player, plugin.messages().get(lives <= 1 ? "actionbar-last-life" : "actionbar-lives"),
                    Messages.placeholders("lives", String.valueOf(lives), "max", String.valueOf(max)));
        }

        drawListName(session, settings, stats, ban.orElse(null), now);

        Shown shown = displays.bossBar() && wants(stats == null ? null : stats.bossBar())
                ? countdown(settings, ban.orElse(null), stats, uuid, now) : null;
        if (shown == null) {
            session.bar.hide();
            return;
        }
        DisplaySettings.Bar bar = switch (shown.countdown()) {
            case SPECTATOR -> displays.spectator();
            case COMBAT -> displays.combat();
            case GRACE -> displays.grace();
        };
        String key = switch (shown.countdown()) {
            case SPECTATOR -> "bossbar-spectator";
            case COMBAT -> "bossbar-combat";
            case GRACE -> "bossbar-grace";
        };
        session.bar.show(plugin.messages().get(key), Messages.placeholders("time",
                DurationFormatter.format(shown.remainingMs())), shown.progress(), bar.color(), bar.style());
    }

    /**
     * The {@code lives-prefix} message in front of the name in the player list, or the
     * {@code lives-prefix-spectator} one while the player serves a spectator-mode ban. Only
     * sent when it changes. Entity thread.
     */
    private void drawListName(Session session, PaperSettings settings, PlayerStats stats, Ban ban, long now) {
        Player player = session.player;
        String template = null;
        java.util.Map<String, String> placeholders = java.util.Map.of();
        if (settings.effects().livesInPlayerList() && settings.lives().enabled()
                && !player.hasPermission(Enforcement.BYPASS_PERMISSION)) {
            RankSettings rank = plugin.enforcement().rankOf(player);
            boolean spectator = ban != null && ban.mode() == BanMode.SPECTATOR;
            template = plugin.messages().get(spectator ? "lives-prefix-spectator" : "lives-prefix") + "<player>";
            placeholders = livesPlaceholders(settings, rank, stats, player, now);
        }
        String key = template == null ? null : template + '\u0000' + placeholders;
        if (java.util.Objects.equals(key, session.listName)) {
            return;
        }
        plugin.text().playerListName(player, template, placeholders);
        session.listName = key;
    }

    /**
     * {@code <lives>}, {@code <max>} and {@code <player>} for the lives prefix, with
     * regeneration applied up to now. For the player-list name and for placeholders.
     */
    public java.util.Map<String, String> livesPlaceholders(PaperSettings settings, RankSettings rank,
                                                           PlayerStats stats, Player player, long now) {
        int lives = currentLives(settings, rank, stats, player.getUniqueId(), player.getName(), now);
        return Messages.placeholders("lives", String.valueOf(lives),
                "max", String.valueOf(DeathRules.maxLives(settings.lives(), rank)), "player", player.getName());
    }

    /** The countdown the boss bar shows now, null for none. */
    Shown countdown(PaperSettings settings, Ban ban, PlayerStats stats, UUID uuid, long now) {
        DisplaySettings displays = settings.displays();
        if (ban != null) {
            if (ban.mode() == BanMode.SPECTATOR && displays.spectator().enabled()) {
                long remaining = ban.remainingMillis(now);
                return new Shown(Countdown.SPECTATOR, remaining, ban.isPermanent() ? 1f
                        : share(remaining, ban.durationMillis()));
            }
            return null;
        }
        if (displays.combat().enabled() && settings.combatLog().enabled()) {
            CombatTracker combat = plugin.combat();
            Optional<CombatTracker.Tag> tag = combat.active(uuid);
            if (tag.isPresent()) {
                long remaining = tag.get().until() - combat.now();
                return new Shown(Countdown.COMBAT, remaining, share(remaining, settings.combatLog().tagMs()));
            }
        }
        if (displays.grace().enabled() && stats != null) {
            long grace = DeathRules.graceLeftMs(settings, stats, now);
            if (grace > 0) {
                long total = settings.gracePeriodMs();
                return new Shown(Countdown.GRACE, grace, total == Long.MAX_VALUE ? 1f : share(grace, total));
            }
        }
        return null;
    }

    /** Lives with regeneration applied up to now, without writing anything. */
    private static int currentLives(PaperSettings settings, RankSettings rank, PlayerStats stats, UUID uuid,
                                    String name, long now) {
        PlayerStats base = stats != null ? stats : PlayerStats.empty(uuid, name);
        return DeathRules.lives(settings, rank, DeathRules.regenerate(settings, rank, base, now));
    }

    private static boolean wants(Boolean preference) {
        return preference == null || preference;
    }

    private static float share(long remaining, long total) {
        if (total <= 0) {
            return 1f;
        }
        return (float) Math.max(0d, Math.min(1d, (double) remaining / total));
    }

    private void hide(Session session) {
        try {
            session.bar.hide();
            if (session.listName != null) {
                session.listName = null;
                plugin.text().playerListName(session.player, null, java.util.Map.of());
            }
        } catch (RuntimeException e) {
            plugin.log().debug("Could not reset the displays of " + session.player.getName() + ": " + e);
        }
    }

    /** Whether the player has a refresh loop. */
    boolean running(UUID uuid) {
        return sessions.containsKey(uuid);
    }
}
