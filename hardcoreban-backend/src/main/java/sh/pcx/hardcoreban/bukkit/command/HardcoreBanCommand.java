package sh.pcx.hardcoreban.bukkit.command;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import sh.pcx.hardcoreban.bukkit.Enforcement;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;
import sh.pcx.hardcoreban.bukkit.bedrock.Bedrock;
import sh.pcx.hardcoreban.bukkit.config.ConfigFiles;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.bukkit.gui.AdminGui;
import sh.pcx.hardcoreban.bukkit.platform.AsyncCompleter;
import sh.pcx.hardcoreban.bukkit.service.ErrorReports;
import sh.pcx.hardcoreban.bukkit.service.LanguageFiles;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathInfo;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.KnownPlayer;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.pcxapi.ErrorReport;
import sh.pcx.hardcoreban.common.pcxapi.PluginInfo;
import sh.pcx.hardcoreban.common.pcxapi.ServiceClient;
import sh.pcx.hardcoreban.common.pcxapi.ServiceException;
import sh.pcx.hardcoreban.common.rules.DeathRules;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.stats.Leaderboards;
import sh.pcx.hardcoreban.common.time.BanDuration;
import sh.pcx.hardcoreban.common.time.DurationFormatter;
import sh.pcx.hardcoreban.common.time.DurationParser;

/**
 * {@code /hardcoreban} (aliases {@code /hcb}, {@code /hcban}): one command tree for every
 * platform. Executed through Bukkit's CommandExecutor on all three; tab completion through the
 * TabCompleter, or Paper's AsyncTabCompleteEvent where available ({@link #complete} only reads
 * the ban cache and the online player list, so it is safe on any thread).
 *
 * <p>Player names are resolved from the online players, then the ban cache, then the
 * database (asynchronously). {@code Bukkit.getOfflinePlayer(String)}, which can block on a
 * web lookup, is never used.
 */
public final class HardcoreBanCommand implements CommandExecutor, TabCompleter, AsyncCompleter {

    /** Command name and aliases, as declared in plugin.yml. */
    public static final Set<String> LABELS = Set.of("hardcoreban", "hcb", "hcban");

    static final int PAGE_SIZE = 10;
    static final int HISTORY_LIMIT = 10;
    private static final int MAX_COMPLETIONS = 50;
    private static final List<String> DURATIONS = List.of("30m", "1h", "12h", "1d", "7d", "30d", "permanent");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @FunctionalInterface
    private interface Handler {
        /** @param args the arguments after the subcommand */
        void run(CommandSender sender, String label, String[] args);
    }

    /** The help text is the message {@code help-<name>}. */
    private record Subcommand(String name, List<String> aliases, String permission, String syntax,
                              Handler handler) {

        boolean matches(String word) {
            return name.equals(word) || aliases.contains(word);
        }

        String usage(String label) {
            return "/" + label + " " + name + (syntax.isEmpty() ? "" : " " + syntax);
        }
    }

    private final HardcoreBanPlugin plugin;
    private final List<Subcommand> subcommands;

    public HardcoreBanCommand(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
        this.subcommands = List.of(
                new Subcommand("ban", List.of(), "hardcoreban.ban", "<player> <duration> [reason]", this::ban),
                new Subcommand("unban", List.of("pardon", "reset"), "hardcoreban.unban", "<player> [reason]",
                        this::unban),
                new Subcommand("check", List.of(), "hardcoreban.check", "[player]", this::check),
                new Subcommand("list", List.of(), "hardcoreban.list", "[page]", this::list),
                new Subcommand("history", List.of(), "hardcoreban.history", "<player>", this::history),
                new Subcommand("lives", List.of(), "hardcoreban.lives", "<player> [add|set|remove <amount>]",
                        this::lives),
                new Subcommand("revive", List.of(), REVIVE_PERMISSION, "<player> [reason]", this::revive),
                new Subcommand("reviveitem", List.of(), "hardcoreban.reviveitem", "<player> [amount]",
                        this::reviveItem),
                new Subcommand("gui", List.of("menu"), AdminGui.PERMISSION, "[page]", this::gui),
                new Subcommand("stats", List.of(), STATS_PERMISSION, "[player]", this::stats),
                new Subcommand("top", List.of(), "hardcoreban.top", "<deaths|survival|bans> [page]", this::top),
                new Subcommand("display", List.of(), "hardcoreban.display", "<actionbar|bossbar> <on|off>",
                        this::display),
                new Subcommand("reload", List.of(), "hardcoreban.reload", "", this::reload),
                new Subcommand("info", List.of(), "hardcoreban.info", "", this::info),
                new Subcommand("changelog", List.of(), "hardcoreban.changelog", "", this::changelog),
                new Subcommand("language", List.of(), "hardcoreban.language", "download <code>", this::language),
                new Subcommand("report", List.of(), "hardcoreban.report", "[notes] | confirm", this::report));
    }

    // ------------------------------------------------------------------ dispatch

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            help(sender, label);
            return true;
        }
        Subcommand sub = find(args[0]);
        if (sub == null) {
            send(sender, "unknown-subcommand", "label", label);
            return true;
        }
        if (!allowed(sub, sender)) {
            String off = serviceSwitchOff(sub, sender);
            if (off != null) {
                send(sender, "service-off", "setting", off);
            } else {
                send(sender, "no-permission");
            }
            return true;
        }
        sub.handler().run(sender, label, Arrays.copyOfRange(args, 1, args.length));
        return true;
    }

    /**
     * Whether the sender may use (and sees) the subcommand. Some only count while their feature
     * is switched on: revive for non-staff with the revive item, display with a display, gui with
     * admin-gui, stats and top with stats, and changelog, language and report with their
     * switches under service.
     */
    private boolean allowed(Subcommand sub, CommandSender sender) {
        PaperSettings settings = plugin.settings();
        return switch (sub.name()) {
            case "revive" -> sender.hasPermission(REVIVE_PERMISSION)
                    || settings.revive().itemEnabled() && sender.hasPermission(REVIVE_ITEM_PERMISSION);
            case "display" -> settings.displays().anyEnabled() && sender.hasPermission(sub.permission());
            case "gui" -> settings.adminGui().enabled() && sender.hasPermission(sub.permission());
            case "stats", "top" -> settings.stats().enabled() && sender.hasPermission(sub.permission());
            case "changelog" -> settings.service().changelog() && sender.hasPermission(sub.permission());
            case "language" -> settings.service().languages() && sender.hasPermission(sub.permission());
            case "report" -> settings.service().reports() && sender.hasPermission(sub.permission());
            default -> sender.hasPermission(sub.permission());
        };
    }

    /**
     * For a PCX service command the sender has the permission for, but whose switch is off: the
     * switch to turn on ({@code service.enabled} first, then the command's own); otherwise null.
     */
    private String serviceSwitchOff(Subcommand sub, CommandSender sender) {
        String part = switch (sub.name()) {
            case "changelog" -> "changelog";
            case "language" -> "languages";
            case "report" -> "reports";
            default -> null;
        };
        if (part == null || !sender.hasPermission(sub.permission())) {
            return null;
        }
        return plugin.settings().service().enabled() ? "service." + part : "service.enabled";
    }

    private Subcommand find(String word) {
        String lower = word.toLowerCase(Locale.ROOT);
        for (Subcommand sub : subcommands) {
            if (sub.matches(lower)) {
                return sub;
            }
        }
        return null;
    }

    private void help(CommandSender sender, String label) {
        send(sender, "help-header", "version", plugin.getDescription().getVersion());
        for (Subcommand sub : subcommands) {
            if (allowed(sub, sender)) {
                send(sender, "help-entry", "usage", sub.usage(label), "description",
                        plain(plugin.messages().get("help-" + sub.name()), Map.of()));
            }
        }
    }

    private void usage(CommandSender sender, String label, String subcommand) {
        send(sender, "usage", "usage", find(subcommand).usage(label));
    }

    // ------------------------------------------------------------------ subcommands

    private void ban(CommandSender sender, String label, String[] args) {
        if (args.length < 2) {
            usage(sender, label, "ban");
            return;
        }
        BanDuration duration;
        try {
            duration = DurationParser.parse(args[1]);
        } catch (IllegalArgumentException e) {
            send(sender, "invalid-duration", "error", e.getMessage());
            return;
        }
        String reason = args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : null;
        lookup(sender, args[0], target -> {
            long now = plugin.service().now();
            Player online = Bukkit.getPlayer(target.uuid());
            Ban proposed = Ban.simple(target.uuid(), target.name(), now, duration.expiryFrom(now), BanSource.ADMIN,
                    reason, sender.getName());
            Optional<Ban> issued = plugin.enforcement().issue(online, proposed);
            if (issued.isEmpty()) {
                send(sender, "ban-cancelled", "player", target.name());
                return;
            }
            Ban ban = issued.get();
            send(sender, "banned", "player", ban.name(), "time", plugin.messages().duration(ban.durationMillis()));
            plugin.log().info(sender.getName() + " hardcore-banned " + ban.name() + " for "
                    + DurationFormatter.format(ban.durationMillis())
                    + (reason == null ? "" : " (" + reason + ")"));
            if (online != null) {
                plugin.enforcement().kickForAdminBan(online, ban);
            }
        });
    }

    private void unban(CommandSender sender, String label, String[] args) {
        if (args.length < 1) {
            usage(sender, label, "unban");
            return;
        }
        String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : null;
        lookup(sender, args[0], target -> {
            if (pardon(sender, target, reason)) {
                return;
            }
            // Not in this server's cache. On a shared database another server may have banned
            // the player since the last refresh: read the ban list now and try once more before
            // saying the player is not banned.
            whenDone(sender, plugin.service().refreshNow(), refreshed -> {
                if (!pardon(sender, target, reason)) {
                    send(sender, "not-banned", "player", target.name());
                }
            });
        });
    }

    /** Lifts {@code target}'s ban if the cache has one, and says so; false when it has none. */
    private boolean pardon(CommandSender sender, KnownPlayer target, String reason) {
        Optional<Ban> lifted = plugin.enforcement().pardon(target.uuid(), sender.getName(), reason);
        if (lifted.isEmpty()) {
            return false;
        }
        send(sender, "unbanned", "player", lifted.get().name());
        plugin.log().info(sender.getName() + " lifted the hardcore ban of " + lifted.get().name()
                + (reason == null ? "" : " (" + reason + ")"));
        return true;
    }

    private void check(CommandSender sender, String label, String[] args) {
        Consumer<KnownPlayer> show = target -> {
            Optional<Ban> ban = plugin.service().activeBan(target.uuid());
            if (ban.isPresent()) {
                Map<String, String> placeholders = new java.util.LinkedHashMap<>(
                        plugin.enforcement().banPlaceholders(ban.get()));
                placeholders.put("player", ban.get().name());
                plugin.text().send(sender, plugin.messages().get(Enforcement.automatic(ban.get())
                        ? "check-banned-auto" : "check-banned"), placeholders);
            } else {
                send(sender, "check-not-banned", "player", target.name());
            }
        };
        if (args.length == 0) {
            if (sender instanceof Player player) {
                show.accept(new KnownPlayer(player.getUniqueId(), player.getName()));
            } else {
                usage(sender, label, "check");
            }
            return;
        }
        lookup(sender, args[0], show);
    }

    private void list(CommandSender sender, String label, String[] args) {
        int page = 1;
        if (args.length > 0) {
            try {
                page = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                page = -1;
            }
            if (page < 1) {
                send(sender, "invalid-page", "page", args[0]);
                return;
            }
        }
        BanService service = plugin.service();
        List<Ban> bans = service.activeBans();
        if (bans.isEmpty()) {
            send(sender, "list-empty");
            return;
        }
        int pages = (bans.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        page = Math.min(page, pages);
        send(sender, "list-header", "count", String.valueOf(bans.size()), "page", String.valueOf(page),
                "pages", String.valueOf(pages));
        long now = service.now();
        for (Ban ban : bans.subList((page - 1) * PAGE_SIZE, Math.min(bans.size(), page * PAGE_SIZE))) {
            send(sender, "list-entry", "player", ban.name(), "time", plugin.messages().duration(ban.remainingMillis(now)),
                    "source", plugin.enforcement().describe(ban));
        }
    }

    private void history(CommandSender sender, String label, String[] args) {
        if (args.length < 1) {
            usage(sender, label, "history");
            return;
        }
        lookup(sender, args[0], target -> whenDone(sender, plugin.service().history(target.uuid(), HISTORY_LIMIT),
                entries -> {
                    if (entries.isEmpty()) {
                        send(sender, "history-empty", "player", target.name());
                        return;
                    }
                    send(sender, "history-header", "player", target.name());
                    long now = plugin.service().now();
                    DateTimeFormatter date = DATE.withZone(ZoneId.systemDefault());
                    for (HistoryEntry entry : entries) {
                        Ban ban = entry.ban();
                        send(sender, "history-entry",
                                "date", date.format(Instant.ofEpochMilli(ban.createdAt())),
                                "source", plugin.enforcement().sourceName(ban.source()),
                                "duration", plugin.messages().duration(ban.durationMillis()),
                                "status", status(entry, now));
                        DeathInfo death = ban.death();
                        if (death != null) {
                            send(sender, "history-death",
                                    "cause", plugin.enforcement().causeName(death.cause()),
                                    "world", death.world() == null ? "-" : death.world(),
                                    "x", String.valueOf((long) Math.floor(death.x())),
                                    "y", String.valueOf((long) Math.floor(death.y())),
                                    "z", String.valueOf((long) Math.floor(death.z())));
                        }
                    }
                }));
    }

    private static final List<String> LIVES_ACTIONS = List.of("add", "set", "remove");

    private void lives(CommandSender sender, String label, String[] args) {
        PaperSettings settings = plugin.settings();
        if (!settings.lives().enabled()) {
            send(sender, "lives-disabled");
            return;
        }
        if (args.length != 1 && args.length != 3) {
            usage(sender, label, "lives");
            return;
        }
        String action = args.length == 3 ? args[1].toLowerCase(Locale.ROOT) : "show";
        long amount = 0;
        if (args.length == 3) {
            if (!LIVES_ACTIONS.contains(action)) {
                usage(sender, label, "lives");
                return;
            }
            try {
                amount = Long.parseLong(args[2]);
            } catch (NumberFormatException e) {
                send(sender, "invalid-number", "amount", args[2]);
                return;
            }
            if (amount < 0) {
                send(sender, "invalid-number", "amount", args[2]);
                return;
            }
        }
        long change = amount;
        lookup(sender, args[0], target -> {
            BanService service = plugin.service();
            if (!service.isKnown()) {
                send(sender, "not-loaded");
                return;
            }
            // A rank is a permission, so it is only known for an online player.
            Player online = Bukkit.getPlayer(target.uuid());
            RankSettings rank = online == null ? null : plugin.enforcement().rankOf(online);
            long now = service.now();
            PlayerStats stats;
            if (action.equals("show")) {
                stats = DeathRules.regenerate(settings, rank,
                        service.stats(target.uuid()).orElseGet(() -> PlayerStats.empty(target.uuid(), target.name())),
                        now);
            } else {
                stats = service.updateStats(target.uuid(), target.name(), current -> {
                    PlayerStats base = DeathRules.regenerate(settings, rank, current, now);
                    long lives = DeathRules.lives(settings, rank, base);
                    long wanted = switch (action) {
                        case "add" -> lives + change;
                        case "remove" -> lives - change;
                        default -> change;
                    };
                    return base.withLives(DeathRules.clampLives(settings, rank, wanted), now);
                });
                plugin.log().info(sender.getName() + " changed the lives of " + target.name() + ": " + action + " "
                        + change + " -> " + stats.lives());
            }
            String lives = String.valueOf(DeathRules.lives(settings, rank, stats));
            String max = String.valueOf(DeathRules.maxLives(settings.lives(), rank));
            if (action.equals("show")) {
                send(sender, "lives-show", "player", target.name(), "lives", lives, "max", max,
                        "level", String.valueOf(stats.banLevel()));
            } else {
                send(sender, "lives-changed", "player", target.name(), "lives", lives, "max", max);
            }
        });
    }

    public static final String REVIVE_PERMISSION = "hardcoreban.revive";
    public static final String REVIVE_ITEM_PERMISSION = "hardcoreban.revive.item";

    /**
     * Staff ({@code hardcoreban.revive}) revive anyone for free. Other players need the revive
     * item in their main hand (and the experience it costs), and can only revive players who
     * died, not players banned by staff.
     */
    private void revive(CommandSender sender, String label, String[] args) {
        if (args.length < 1) {
            usage(sender, label, "revive");
            return;
        }
        String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : null;
        boolean staff = sender.hasPermission(REVIVE_PERMISSION);
        if (!staff && !canPayForRevive(sender)) {
            return;
        }
        lookup(sender, args[0], target -> {
            Optional<Ban> active = plugin.service().activeBan(target.uuid());
            if (active.isEmpty()) {
                send(sender, "not-banned", "player", target.name());
                return;
            }
            Ban ban = active.get();
            Player reviver = sender instanceof Player player ? player : null;
            if (!staff) {
                if (reviver != null && reviver.getUniqueId().equals(ban.uuid())) {
                    send(sender, "revive-self");
                    return;
                }
                if (ban.source() == BanSource.ADMIN) {
                    send(sender, "revive-admin-ban", "player", ban.name());
                    return;
                }
                // The hand may have changed while the name was looked up.
                if (!canPayForRevive(sender)) {
                    return;
                }
            }
            switch (plugin.enforcement().revive(ban, sender.getName(), reviver, !staff, reason)) {
                case CANCELLED -> send(sender, "revive-cancelled", "player", ban.name());
                case NOT_BANNED -> send(sender, "not-banned", "player", ban.name());
                case REVIVED -> {
                    if (!staff) {
                        payForRevive(reviver);
                    }
                    send(sender, "revived", "player", ban.name());
                }
            }
        });
    }

    /** Tells the sender what is missing when they cannot revive with the item. */
    private boolean canPayForRevive(CommandSender sender) {
        PaperSettings settings = plugin.settings();
        if (!settings.revive().itemEnabled() || !sender.hasPermission(REVIVE_ITEM_PERMISSION)) {
            send(sender, "no-permission");
            return false;
        }
        if (!(sender instanceof Player player)) {
            send(sender, "players-only");
            return false;
        }
        if (!plugin.reviveItems().isReviveItem(player.getInventory().getItemInMainHand())) {
            send(sender, "revive-need-item");
            return false;
        }
        int cost = settings.revive().xpCost();
        if (player.getLevel() < cost) {
            send(sender, "revive-need-xp", "levels", String.valueOf(cost));
            return false;
        }
        return true;
    }

    /** Takes one revive item from the main hand and the experience cost. Player's thread. */
    private void payForRevive(Player player) {
        org.bukkit.inventory.ItemStack hand = player.getInventory().getItemInMainHand();
        if (plugin.reviveItems().isReviveItem(hand)) {
            if (hand.getAmount() <= 1) {
                player.getInventory().setItemInMainHand(null);
            } else {
                hand.setAmount(hand.getAmount() - 1);
                player.getInventory().setItemInMainHand(hand);
            }
        }
        int cost = plugin.settings().revive().xpCost();
        if (cost > 0) {
            player.setLevel(Math.max(0, player.getLevel() - cost));
        }
    }

    private void reviveItem(CommandSender sender, String label, String[] args) {
        if (args.length < 1 || args.length > 2) {
            usage(sender, label, "reviveitem");
            return;
        }
        int amount = 1;
        if (args.length == 2) {
            try {
                amount = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                amount = -1;
            }
            if (amount < 1 || amount > 64 * 36) {
                send(sender, "invalid-number", "amount", args[1]);
                return;
            }
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            send(sender, "player-offline", "player", args[0]);
            return;
        }
        int count = amount;
        plugin.scheduler().runForEntity(target, () -> {
            org.bukkit.inventory.ItemStack items = plugin.reviveItems().create(1);
            int left = count;
            while (left > 0) {
                org.bukkit.inventory.ItemStack stack = items.clone();
                stack.setAmount(Math.min(left, stack.getMaxStackSize()));
                left -= stack.getAmount();
                for (org.bukkit.inventory.ItemStack rest : target.getInventory().addItem(stack).values()) {
                    target.getWorld().dropItemNaturally(target.getLocation(), rest);
                }
            }
        }, null);
        send(sender, "revive-item-given", "player", target.getName(), "amount", String.valueOf(count));
    }

    private static final List<String> DISPLAYS = List.of("actionbar", "bossbar");

    /** A player's own display preference, stored with their player data. */
    private void display(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "players-only");
            return;
        }
        String which = args.length == 2 ? args[0].toLowerCase(Locale.ROOT) : "";
        String state = args.length == 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (!DISPLAYS.contains(which) || !(state.equals("on") || state.equals("off"))) {
            usage(sender, label, "display");
            return;
        }
        BanService service = plugin.service();
        if (!service.isKnown()) {
            send(sender, "not-loaded");
            return;
        }
        boolean on = state.equals("on");
        service.updateStats(player.getUniqueId(), player.getName(),
                stats -> which.equals("actionbar") ? stats.withActionBar(on) : stats.withBossBar(on));
        send(sender, "display-changed", "display", plain(plugin.messages().get("display-name-" + which), Map.of()),
                "state", plain(plugin.messages().get(on ? "state-on" : "state-off"), Map.of()));
        plugin.displays().refreshSoon(player);
    }

    private void gui(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "players-only");
            return;
        }
        int page = 1;
        if (args.length > 0) {
            try {
                page = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                page = -1;
            }
            if (page < 1) {
                send(sender, "invalid-page", "page", args[0]);
                return;
            }
        }
        plugin.adminGui().open(player, page);
    }

    public static final String STATS_PERMISSION = "hardcoreban.stats";
    public static final String STATS_OTHERS_PERMISSION = "hardcoreban.stats.others";
    static final int RECENT_LIVES = 5;

    /** Your own statistics, or (with hardcoreban.stats.others) anyone's. */
    private void stats(CommandSender sender, String label, String[] args) {
        if (args.length > 1) {
            usage(sender, label, "stats");
            return;
        }
        if (args.length == 0) {
            if (sender instanceof Player player) {
                showStats(sender, new KnownPlayer(player.getUniqueId(), player.getName()));
            } else {
                usage(sender, label, "stats");
            }
            return;
        }
        boolean self = sender instanceof Player player && player.getName().equalsIgnoreCase(args[0]);
        if (!self && !sender.hasPermission(STATS_OTHERS_PERMISSION)) {
            send(sender, "no-permission");
            return;
        }
        lookup(sender, args[0], target -> showStats(sender, target));
    }

    private void showStats(CommandSender sender, KnownPlayer target) {
        BanService service = plugin.service();
        PaperSettings settings = plugin.settings();
        Optional<PlayerStats> known = service.stats(target.uuid());
        Optional<Ban> ban = service.activeBan(target.uuid());
        if (known.isEmpty() && ban.isEmpty()) {
            send(sender, "stats-none", "player", target.name());
            return;
        }
        long now = service.now();
        PlayerStats stats = known.orElseGet(() -> PlayerStats.empty(target.uuid(), target.name()));
        send(sender, "stats-header", "player", target.name());
        String status = plugin.enforcement().statusName(ban);
        if (ban.isPresent()) {
            status = plain(plugin.messages().get("stats-status-time"), Messages.placeholders("status", status,
                    "time", plugin.messages().duration(ban.get().remainingMillis(now))));
        }
        send(sender, "stats-status", "status", status);
        if (settings.lives().enabled()) {
            Player online = Bukkit.getPlayer(target.uuid());
            RankSettings rank = online == null ? null : plugin.enforcement().rankOf(online);
            PlayerStats regenerated = DeathRules.regenerate(settings, rank, stats, now);
            send(sender, "stats-lives", "lives", String.valueOf(DeathRules.lives(settings, rank, regenerated)),
                    "max", String.valueOf(DeathRules.maxLives(settings.lives(), rank)));
        }
        send(sender, "stats-counts", "deaths", String.valueOf(stats.deaths()), "bans", String.valueOf(stats.bans()),
                "level", String.valueOf(stats.banLevel()));
        long current = ban.isPresent() ? 0 : stats.currentSurvivalMs(now);
        send(sender, "stats-survival",
                "current", current > 0 ? plugin.messages().duration(current) : "-",
                "longest", plugin.messages().duration(Leaderboards.longestLifeMs(stats, now, ban.isPresent())));
        if (stats.lastDeathAt() > 0) {
            send(sender, "stats-last-death", "cause", plugin.enforcement().causeName(stats.lastDeathCause()),
                    "ago", plugin.messages().duration(Math.max(0, now - stats.lastDeathAt())));
        }
        whenDone(sender, service.deaths(target.uuid(), RECENT_LIVES), deaths -> {
            if (deaths.isEmpty()) {
                return;
            }
            send(sender, "stats-lives-header");
            DateTimeFormatter date = DATE.withZone(ZoneId.systemDefault());
            for (DeathRecord death : deaths) {
                send(sender, "stats-life-entry",
                        "date", date.format(Instant.ofEpochMilli(death.diedAt())),
                        "survived", death.survivalMs() > 0 ? plugin.messages().duration(death.survivalMs()) : "-",
                        "cause", plugin.enforcement().causeName(death.death() == null ? null : death.death().cause()));
            }
        });
    }

    private static final List<String> TOP_CATEGORIES =
            Arrays.stream(Leaderboards.Category.values()).map(Leaderboards.Category::key).toList();

    /** The top list of a category, from the cached player data. */
    private void top(CommandSender sender, String label, String[] args) {
        Optional<Leaderboards.Category> category = args.length == 0 ? Optional.empty()
                : Leaderboards.Category.parse(args[0]);
        if (category.isEmpty() || args.length > 2) {
            usage(sender, label, "top");
            return;
        }
        int page = 1;
        if (args.length == 2) {
            try {
                page = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                page = -1;
            }
            if (page < 1) {
                send(sender, "invalid-page", "page", args[1]);
                return;
            }
        }
        BanService service = plugin.service();
        List<Leaderboards.Entry> entries = Leaderboards.top(service.allStats(), category.get(), service.now(),
                uuid -> service.activeBan(uuid).isPresent());
        String name = categoryName(category.get());
        if (entries.isEmpty()) {
            send(sender, "top-empty", "category", name);
            return;
        }
        int pages = Leaderboards.pages(entries.size(), PAGE_SIZE);
        page = Math.min(page, pages);
        send(sender, "top-header", "category", name, "page", String.valueOf(page), "pages", String.valueOf(pages));
        for (Leaderboards.Entry entry : Leaderboards.page(entries, page, PAGE_SIZE)) {
            send(sender, "top-entry", "rank", String.valueOf(entry.rank()), "player", entry.name(),
                    "value", formatValue(plugin.messages(), category.get(), entry.value()));
        }
    }

    /** The category's display name (messages top-name-*). */
    private String categoryName(Leaderboards.Category category) {
        return plugin.text().plain(plugin.messages().get("top-name-" + category.key()), Map.of());
    }

    /** A top-list value for players: a duration for survival, a number otherwise. */
    public static String formatValue(Messages messages, Leaderboards.Category category, long value) {
        return category == Leaderboards.Category.SURVIVAL ? messages.duration(value) : String.valueOf(value);
    }

    /** The status of a history entry, in the messages' language (history-status-*). */
    String status(HistoryEntry entry, long now) {
        Ban ban = entry.ban();
        if (entry.isOpen()) {
            return ban.isExpired(now) ? plain(plugin.messages().get("history-status-expired"), Map.of())
                    : plain(plugin.messages().get("history-status-active"),
                    Messages.placeholders("time", plugin.messages().duration(ban.remainingMillis(now))));
        }
        String by = entry.liftedBy() == null ? ""
                : plain(plugin.messages().get("history-lifted-by"), Messages.placeholders("player", entry.liftedBy()));
        String why = entry.liftReason() == null ? ""
                : plain(plugin.messages().get("history-lift-reason"), Messages.placeholders("reason", entry.liftReason()));
        String key = switch (entry.liftType() == null ? sh.pcx.hardcoreban.common.model.LiftType.OTHER : entry.liftType()) {
            case EXPIRED -> "history-status-expired";
            case PARDONED -> "history-status-pardoned";
            case REVIVED -> "history-status-revived";
            case REPLACED -> "history-status-replaced";
            case OTHER -> "history-status-removed";
        };
        return plain(plugin.messages().get(key), Messages.placeholders("by", by, "reason", why));
    }

    private void reload(CommandSender sender, String label, String[] args) {
        HardcoreBanPlugin.ReloadResult result = plugin.reload();
        if (result.error() != null) {
            send(sender, "reload-failed", "error", result.error());
            return;
        }
        send(sender, "reload-done");
        for (String problem : result.problems()) {
            send(sender, "reload-problem", "problem", problem);
        }
        if (result.storageChanged()) {
            send(sender, "reload-storage-changed");
        }
    }

    private void info(CommandSender sender, String label, String[] args) {
        BanService.Status status = plugin.service().status();
        send(sender, "info-header", "version", plugin.getDescription().getVersion(),
                "platform", plugin.platform().type().displayName());
        String state = plain(plugin.messages().get(!status.connected() ? "info-state-disconnected"
                : !status.loaded() ? "info-state-loading"
                : status.healthy() ? "info-state-connected" : "info-state-failing"), Map.of());
        send(sender, "info-storage", "storage", plugin.settings().storage().describe(), "state", state);
        send(sender, "info-bans", "bans", String.valueOf(status.activeBans()),
                "players", String.valueOf(status.knownPlayers()), "pending", String.valueOf(status.pendingWrites()));
        Bedrock bedrock = plugin.bedrock();
        if (bedrock.available()) {
            send(sender, "info-bedrock", "prefix", bedrock.prefix());
        }
        if (status.clockOffsetMs() != 0) {
            send(sender, "info-clock", "offset", status.clockOffsetMs() + " ms");
        }
        if (status.lastError() != null) {
            send(sender, "info-error", "error", status.lastError());
        }
    }

    // ------------------------------------------------------------------ PCX service

    /** Releases {@code changelog} lists. */
    private static final int CHANGELOG_RELEASES = 5;

    /** The recent releases, from the last answer, or asked for now when there is none yet. */
    private void changelog(CommandSender sender, String label, String[] args) {
        if (args.length > 0) {
            usage(sender, label, "changelog");
            return;
        }
        Optional<PluginInfo> known = plugin.serviceClient().info();
        if (known.isPresent()) {
            showChangelog(sender, known.get());
            return;
        }
        CompletableFuture<Optional<PluginInfo>> asked = new CompletableFuture<>();
        plugin.scheduler().runAsync(() -> plugin.serviceClient().fetch().whenComplete((answer, error) ->
                asked.complete(answer == null ? Optional.empty() : answer)));
        whenDone(sender, asked, answer -> {
            if (answer.isEmpty()) {
                send(sender, "service-unreachable", "error", "no answer");
            } else {
                showChangelog(sender, answer.get());
            }
        });
    }

    private void showChangelog(CommandSender sender, PluginInfo info) {
        send(sender, "changelog-header", "version", plugin.getDescription().getVersion());
        if (info.changelog().isEmpty()) {
            send(sender, "changelog-empty");
            return;
        }
        for (PluginInfo.Release release : info.changelog().subList(0,
                Math.min(CHANGELOG_RELEASES, info.changelog().size()))) {
            send(sender, "changelog-release", "version", release.version(),
                    "date", release.date() == null ? "" : release.date());
            for (String note : release.notes()) {
                send(sender, "changelog-note", "note", note);
            }
        }
    }

    /** {@code language download <code>}: fetches, checks and saves a translation. */
    private void language(CommandSender sender, String label, String[] args) {
        if (args.length != 2 || !args[0].equalsIgnoreCase("download")) {
            usage(sender, label, "language");
            return;
        }
        String code = args[1].toLowerCase(Locale.ROOT);
        if (code.equals("en")) {
            send(sender, "language-english");
            return;
        }
        if (!PaperSettings.LANGUAGE_CODE.matcher(code).matches()) {
            send(sender, "language-failed", "code", args[1], "error", "not a language code (such as de or pt_br)");
            return;
        }
        send(sender, "language-downloading", "code", code);
        Path folder = plugin.getDataFolder().toPath();
        CompletableFuture<LanguageFiles.Saved> saved = new CompletableFuture<>();
        plugin.scheduler().runAsync(() -> plugin.serviceClient().translation(code).whenComplete((file, error) -> {
            if (error != null) {
                saved.completeExceptionally(error);
                return;
            }
            try {
                saved.complete(LanguageFiles.save(folder, code, file.text(), bundledMessages(code)));
            } catch (IOException | RuntimeException e) {
                saved.completeExceptionally(e);
            }
        }));
        whenDoneOrFailed(sender, saved, result -> {
            if (result.unchanged()) {
                send(sender, "language-unchanged", "file", result.file());
                return;
            }
            boolean current = plugin.settings().language().equals(code);
            send(sender, current ? "language-saved-current" : "language-saved", "file", result.file(), "code", code);
            if (result.backup() != null) {
                send(sender, "language-backup", "backup", result.backup());
            }
        }, error -> send(sender, "language-failed", "code", code, "error", error));
    }

    /** The messages file the plugin jar carries for {@code code}, null when it carries none. */
    private String bundledMessages(String code) throws IOException {
        if (!PaperSettings.LANGUAGES.contains(code)) {
            return null;
        }
        try (InputStream in = plugin.getResource(ConfigFiles.messagesFile(code))) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * {@code report [notes]} prepares a report and shows it; {@code report confirm} sends the
     * one this sender prepared. Nothing is sent without the confirm.
     */
    private void report(CommandSender sender, String label, String[] args) {
        String requester = sender instanceof Player player ? player.getUniqueId().toString() : "console";
        if (args.length == 1 && args[0].equalsIgnoreCase("confirm")) {
            Optional<ErrorReport> waiting = plugin.reports().take(requester);
            if (waiting.isEmpty()) {
                send(sender, "report-nothing-pending");
                return;
            }
            send(sender, "report-sending");
            CompletableFuture<ServiceClient.Submitted> sent = new CompletableFuture<>();
            plugin.scheduler().runAsync(() -> plugin.serviceClient().report(waiting.get())
                    .whenComplete((done, error) -> {
                        if (error != null) {
                            sent.completeExceptionally(error);
                        } else {
                            sent.complete(done);
                        }
                    }));
            whenDoneOrFailed(sender, sent, done -> send(sender, "report-sent", "url", done.url()),
                    error -> send(sender, "report-failed", "error", error));
            return;
        }
        String notes = String.join(" ", args);
        Path folder = plugin.getDataFolder().toPath();
        ErrorReports.Environment environment = new ErrorReports.Environment(
                ServiceClient.PLUGIN_ID, plugin.getDescription().getVersion(),
                plugin.platform().type().displayName() + " " + Bukkit.getVersion(), plugin.minecraftVersion(),
                System.getProperty("java.version", "unknown"));
        CompletableFuture<ErrorReport> prepared = new CompletableFuture<>();
        plugin.scheduler().runAsync(() -> {
            try {
                String config = Files.readString(folder.resolve(ConfigFiles.CONFIG), StandardCharsets.UTF_8);
                prepared.complete(plugin.reports().prepare(requester, environment, config, notes));
            } catch (IOException | RuntimeException e) {
                prepared.completeExceptionally(e);
            }
        });
        whenDoneOrFailed(sender, prepared, report -> {
            send(sender, "report-header");
            send(sender, "report-summary", "plugin", report.plugin(), "version", report.pluginVersion(),
                    "platform", report.platform(), "minecraft", report.minecraftVersion(), "java", report.javaVersion());
            send(sender, "report-error", "error", report.error().lines().findFirst().orElse(""),
                    "lines", String.valueOf(report.error().lines().count()));
            send(sender, "report-config", "lines", String.valueOf(report.config().lines().count()));
            if (!report.notes().isEmpty()) {
                send(sender, "report-notes", "notes", report.notes());
            }
            send(sender, "report-file", "file", "plugins/" + folder.getFileName() + "/" + ErrorReports.PREVIEW_FILE);
            send(sender, "report-confirm");
        }, error -> send(sender, "report-failed", "error", error));
    }

    /**
     * Like {@link #whenDone}, for an admin's request to the PCX service: {@code failed} gets a
     * message for the admin, with the seconds to wait when the service asked for that.
     */
    private <T> void whenDoneOrFailed(CommandSender sender, CompletableFuture<T> future, Consumer<T> then,
                                      Consumer<String> failed) {
        future.whenComplete((value, error) -> {
            if (!plugin.stopping()) {
                plugin.scheduler().runFor(sender, () -> deliverOrFail(sender, value, error, then, failed));
            }
        });
    }

    private <T> void deliverOrFail(CommandSender sender, T value, Throwable error, Consumer<T> then,
                                   Consumer<String> failed) {
        if (error == null) {
            then.accept(value);
            return;
        }
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof ServiceException service
                && service.kind() == ServiceException.Kind.RATE_LIMITED) {
            send(sender, "report-rate-limited", "seconds", String.valueOf(service.retryAfterSeconds()));
            return;
        }
        failed.accept(cause.getMessage() == null ? cause.toString() : cause.getMessage());
    }

    // ------------------------------------------------------------------ player lookup

    /**
     * Resolves {@code name} and calls {@code then} on the sender's thread: online players and
     * cached names right away, otherwise after an asynchronous database lookup.
     */
    private void lookup(CommandSender sender, String name, Consumer<KnownPlayer> then) {
        Bedrock bedrock = plugin.bedrock();
        Player online = Bukkit.getPlayerExact(name);
        if (online == null && bedrock.available()) {
            // A Bedrock player typed without Floodgate's prefix.
            online = Bukkit.getPlayerExact(bedrock.withPrefix(name));
        }
        if (online != null) {
            then.accept(new KnownPlayer(online.getUniqueId(), online.getName()));
            return;
        }
        UUID uuid = parseUuid(name);
        if (uuid != null) {
            String known = plugin.service().activeBan(uuid).map(Ban::name)
                    .or(() -> plugin.service().stats(uuid).map(s -> s.name()))
                    .orElse(name);
            then.accept(new KnownPlayer(uuid, known));
            return;
        }
        if (bedrock.available() && plugin.service().knownPlayer(name).isEmpty()) {
            Optional<KnownPlayer> prefixed = plugin.service().knownPlayer(bedrock.withPrefix(name));
            if (prefixed.isPresent()) {
                then.accept(prefixed.get());
                return;
            }
        }
        whenDone(sender, findPlayer(name), result -> {
            if (result.isEmpty()) {
                send(sender, "player-not-found", "player", name);
            } else {
                then.accept(result.get());
            }
        });
    }

    /**
     * The database lookup of {@code name}; with Floodgate also as a Bedrock name, and a name
     * typed with Floodgate's prefix that the database does not know is asked from Floodgate.
     * Unprefixed unknown names are never sent to Floodgate, so a Java name cannot match an
     * unrelated Xbox account.
     */
    private CompletableFuture<Optional<KnownPlayer>> findPlayer(String name) {
        CompletableFuture<Optional<KnownPlayer>> found = plugin.service().findPlayer(name);
        Bedrock bedrock = plugin.bedrock();
        if (!bedrock.available() || bedrock.prefix().isEmpty()) {
            return found;
        }
        String prefixed = bedrock.withPrefix(name);
        return found.thenCompose(result -> {
            if (result.isPresent()) {
                return CompletableFuture.completedFuture(result);
            }
            if (!prefixed.equals(name)) {
                return plugin.service().findPlayer(prefixed);
            }
            return bedrock.uuidFor(bedrock.withoutPrefix(name))
                    .thenApply(uuid -> uuid.map(id -> new KnownPlayer(id, prefixed)));
        });
    }

    /**
     * Runs {@code then} with the future's value on the sender's thread (immediately when the
     * future is already complete); a failure is reported as a storage error.
     */
    private <T> void whenDone(CommandSender sender, CompletableFuture<T> future, Consumer<T> then) {
        if (future.isDone()) {
            deliver(sender, future, then);
            return;
        }
        future.whenComplete((value, error) -> plugin.scheduler().runFor(sender, () -> deliver(sender, future, then)));
    }

    private <T> void deliver(CommandSender sender, CompletableFuture<T> future, Consumer<T> then) {
        T value;
        try {
            value = future.join();
        } catch (CompletionException | java.util.concurrent.CancellationException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            send(sender, "storage-error", "error", cause.getMessage() == null ? cause.toString() : cause.getMessage());
            return;
        }
        then.accept(value);
    }

    private static UUID parseUuid(String text) {
        if (text.length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ tab completion

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return complete(sender, args);
    }

    /** Thread-safe: reads only the ban cache and the online player list. */
    @Override
    public List<String> complete(CommandSender sender, String[] args) {
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            if ("help".startsWith(prefix)) {
                out.add("help");
            }
            for (Subcommand sub : subcommands) {
                if (allowed(sub, sender)) {
                    if (sub.name().startsWith(prefix)) {
                        out.add(sub.name());
                    }
                    for (String alias : sub.aliases()) {
                        if (!prefix.isEmpty() && alias.startsWith(prefix)) {
                            out.add(alias);
                        }
                    }
                }
            }
            return out;
        }
        Subcommand sub = find(args[0]);
        if (sub == null || !allowed(sub, sender)) {
            return List.of();
        }
        String current = args[args.length - 1];
        int index = args.length - 2;
        return switch (sub.name()) {
            case "ban" -> index == 0 ? names(current, true, true, false)
                    : index == 1 ? startingWith(DURATIONS, current) : List.of();
            case "unban" -> index == 0 ? names(current, false, false, true) : List.of();
            case "check", "history" -> index == 0 ? names(current, true, true, false) : List.of();
            case "list", "gui" -> index == 0 ? pageNumbers(current) : List.of();
            case "lives" -> index == 0 ? names(current, true, true, false)
                    : index == 1 ? startingWith(LIVES_ACTIONS, current) : List.of();
            case "revive" -> index == 0 ? names(current, false, false, true) : List.of();
            case "display" -> index == 0 ? startingWith(DISPLAYS, current)
                    : index == 1 ? startingWith(List.of("on", "off"), current) : List.of();
            case "stats" -> index == 0 && sender.hasPermission(STATS_OTHERS_PERMISSION)
                    ? names(current, true, true, false) : List.of();
            case "top" -> index == 0 ? startingWith(TOP_CATEGORIES, current) : List.of();
            case "language" -> index == 0 ? startingWith(List.of("download"), current) : List.of();
            case "report" -> index == 0 ? startingWith(List.of("confirm"), current) : List.of();
            case "reviveitem" -> index == 0 ? names(current, true, false, false)
                    : index == 1 ? startingWith(List.of("1", "16", "64"), current) : List.of();
            default -> List.of();
        };
    }

    private List<String> names(String prefix, boolean online, boolean known, boolean banned) {
        Bedrock bedrock = plugin.bedrock();
        Set<String> out = new LinkedHashSet<>();
        if (online) {
            List<Player> players;
            try {
                players = List.copyOf(Bukkit.getOnlinePlayers());
            } catch (java.util.ConcurrentModificationException e) {
                // Completing off the main thread while someone joins; the cache still answers.
                players = List.of();
            }
            for (Player player : players) {
                if (bedrock.matches(player.getName(), prefix)) {
                    out.add(player.getName());
                }
            }
        }
        if (known) {
            out.addAll(plugin.service().namesStartingWith(prefix, MAX_COMPLETIONS));
            if (bedrock.available() && !bedrock.prefix().isEmpty() && !prefix.startsWith(bedrock.prefix())) {
                out.addAll(plugin.service().namesStartingWith(bedrock.withPrefix(prefix), MAX_COMPLETIONS));
            }
        }
        if (banned) {
            for (Ban ban : plugin.service().activeBans()) {
                if (bedrock.matches(ban.name(), prefix)) {
                    out.add(ban.name());
                }
            }
        }
        List<String> sorted = new ArrayList<>(out);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted.size() > MAX_COMPLETIONS ? sorted.subList(0, MAX_COMPLETIONS) : sorted;
    }

    private List<String> pageNumbers(String prefix) {
        long count = plugin.service().activeBans().size();
        int pages = (int) Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= pages && out.size() < MAX_COMPLETIONS; i++) {
            if (String.valueOf(i).startsWith(prefix)) {
                out.add(String.valueOf(i));
            }
        }
        return out;
    }

    private static List<String> startingWith(List<String> options, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.startsWith(lower)).toList();
    }

    // ------------------------------------------------------------------ helpers

    /** A message rendered to plain text, for use inside another message. */
    private String plain(String template, Map<String, String> placeholders) {
        return plugin.text().plain(template, placeholders);
    }

    private void send(CommandSender sender, String key, String... placeholders) {
        plugin.text().send(sender, plugin.messages().get(key), Messages.placeholders(placeholders));
    }

}
