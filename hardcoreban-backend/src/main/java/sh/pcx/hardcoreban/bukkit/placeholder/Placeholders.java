package sh.pcx.hardcoreban.bukkit.placeholder;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.entity.Player;
import sh.pcx.hardcoreban.bukkit.Enforcement;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;
import sh.pcx.hardcoreban.bukkit.command.HardcoreBanCommand;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.rules.DeathRules;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.stats.Leaderboards;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/**
 * The values behind the PlaceholderAPI expansion, without any PlaceholderAPI type, so they
 * work and are tested without it. Only reads the ban cache: safe on any thread, never touches
 * the database. Names are the part after {@code %hardcoreban_}:
 *
 * <ul>
 *   <li>{@code lives}, {@code max_lives}: lives with regeneration up to now ("-" while lives are off)</li>
 *   <li>{@code status}: alive, banned or spectator (messages status-*)</li>
 *   <li>{@code time_remaining}, {@code time_remaining_seconds}: of the active ban, empty / 0 if none</li>
 *   <li>{@code ban_level}, {@code deaths}, {@code bans}, {@code last_cause}</li>
 *   <li>{@code current_life}, {@code longest_life}: survival times</li>
 *   <li>{@code lives_prefix}: the lives-prefix message, with colours</li>
 *   <li>{@code top_<deaths|survival|bans>_<n>_name} and {@code _value}: the n-th place</li>
 * </ul>
 */
public final class Placeholders {

    /** How long a computed top list is reused; scoreboards ask many times a second. */
    static final long TOP_CACHE_MS = 5000;

    private record CachedTop(long at, List<Leaderboards.Entry> entries) {
    }

    private final HardcoreBanPlugin plugin;
    private final Map<Leaderboards.Category, CachedTop> tops = new EnumMap<>(Leaderboards.Category.class);

    public Placeholders(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * @param uuid   the player the placeholder is for, null if none (only top lists work then)
     * @param online the same player if online (for their rank), else null
     * @return the value, or null for an unknown placeholder
     */
    public String resolve(UUID uuid, String name, Player online, String params) {
        String key = params.toLowerCase(Locale.ROOT);
        if (key.startsWith("top_")) {
            return top(key);
        }
        if (uuid == null) {
            return null;
        }
        BanService service = plugin.service();
        PaperSettings settings = plugin.settings();
        long now = service.now();
        Optional<Ban> ban = service.activeBan(uuid);
        PlayerStats stats = service.stats(uuid).orElseGet(() -> PlayerStats.empty(uuid, name));
        return switch (key) {
            case "lives" -> settings.lives().enabled() ? String.valueOf(lives(settings, rank(online), stats, now)) : "-";
            case "max_lives" -> settings.lives().enabled()
                    ? String.valueOf(DeathRules.maxLives(settings.lives(), rank(online))) : "-";
            case "status" -> plugin.enforcement().statusName(ban);
            case "time_remaining" -> ban.map(b -> DurationFormatter.format(b.remainingMillis(now))).orElse("");
            case "time_remaining_seconds" -> ban.map(b -> b.isPermanent() ? "-1"
                    : String.valueOf(b.remainingMillis(now) / 1000)).orElse("0");
            case "ban_level" -> String.valueOf(stats.banLevel());
            case "deaths" -> String.valueOf(stats.deaths());
            case "bans" -> String.valueOf(stats.bans());
            case "last_cause" -> stats.lastDeathCause() == null ? "" : Enforcement.causeName(stats.lastDeathCause());
            case "current_life" -> ban.isPresent() || stats.currentSurvivalMs(now) <= 0 ? ""
                    : DurationFormatter.format(stats.currentSurvivalMs(now));
            case "longest_life" -> DurationFormatter.format(Leaderboards.longestLifeMs(stats, now, ban.isPresent()));
            case "lives_prefix" -> livesPrefix(settings, rank(online), stats, ban.orElse(null), now);
            default -> null;
        };
    }

    private String livesPrefix(PaperSettings settings, RankSettings rank, PlayerStats stats, Ban ban, long now) {
        if (!settings.lives().enabled()) {
            return "";
        }
        boolean spectator = ban != null && ban.mode() == BanMode.SPECTATOR;
        String template = plugin.messages().get(spectator ? "lives-prefix-spectator" : "lives-prefix");
        return plugin.text().legacy(template, Map.of(
                "lives", String.valueOf(lives(settings, rank, stats, now)),
                "max", String.valueOf(DeathRules.maxLives(settings.lives(), rank)),
                "player", stats.name() == null ? "" : stats.name()));
    }

    /** {@code top_<category>_<n>_<name|value>}. */
    private String top(String key) {
        String[] parts = key.split("_");
        if (parts.length != 4) {
            return null;
        }
        Optional<Leaderboards.Category> category = Leaderboards.Category.parse(parts[1]);
        int place;
        try {
            place = Integer.parseInt(parts[2]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (category.isEmpty() || place < 1 || !(parts[3].equals("name") || parts[3].equals("value"))) {
            return null;
        }
        List<Leaderboards.Entry> entries = entries(category.get());
        if (place > entries.size()) {
            return "";
        }
        Leaderboards.Entry entry = entries.get(place - 1);
        return parts[3].equals("name") ? entry.name() : HardcoreBanCommand.formatValue(category.get(), entry.value());
    }

    private List<Leaderboards.Entry> entries(Leaderboards.Category category) {
        BanService service = plugin.service();
        long local = System.currentTimeMillis();
        synchronized (tops) {
            CachedTop cached = tops.get(category);
            if (cached != null && local - cached.at() < TOP_CACHE_MS) {
                return cached.entries();
            }
        }
        List<Leaderboards.Entry> entries = Leaderboards.top(service.allStats(), category, service.now(),
                uuid -> service.activeBan(uuid).isPresent());
        synchronized (tops) {
            tops.put(category, new CachedTop(local, entries));
        }
        return entries;
    }

    private RankSettings rank(Player online) {
        return online == null ? null : plugin.enforcement().rankOf(online);
    }

    private static int lives(PaperSettings settings, RankSettings rank, PlayerStats stats, long now) {
        return DeathRules.lives(settings, rank, DeathRules.regenerate(settings, rank, stats, now));
    }
}
