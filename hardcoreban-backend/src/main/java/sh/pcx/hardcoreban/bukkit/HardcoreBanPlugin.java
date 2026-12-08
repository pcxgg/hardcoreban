package sh.pcx.hardcoreban.bukkit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import org.bukkit.command.PluginCommand;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import sh.pcx.hardcoreban.bukkit.bedrock.Bedrock;
import sh.pcx.hardcoreban.bukkit.command.HardcoreBanCommand;
import sh.pcx.hardcoreban.bukkit.config.ConfigFiles;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.bukkit.gui.AdminGui;
import sh.pcx.hardcoreban.bukkit.placeholder.HardcoreBanExpansion;
import sh.pcx.hardcoreban.bukkit.placeholder.Placeholders;
import sh.pcx.hardcoreban.bukkit.listener.CombatListener;
import sh.pcx.hardcoreban.bukkit.listener.PlayerListener;
import sh.pcx.hardcoreban.bukkit.listener.ReviveItemListener;
import sh.pcx.hardcoreban.bukkit.listener.ServiceNoticeListener;
import sh.pcx.hardcoreban.bukkit.platform.Platform;
import sh.pcx.hardcoreban.bukkit.platform.Scheduler;
import sh.pcx.hardcoreban.bukkit.platform.Text;
import sh.pcx.hardcoreban.bukkit.service.ErrorReports;
import sh.pcx.hardcoreban.bukkit.service.ServiceCheck;
import sh.pcx.hardcoreban.bukkit.service.ServiceNotices;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.pcxapi.ServiceClient;
import sh.pcx.hardcoreban.common.pcxapi.Versions;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.service.PendingJournal;
import sh.pcx.hardcoreban.common.service.PluginLog;
import sh.pcx.hardcoreban.common.service.StorageThread;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.SqlBanStorage;
import sh.pcx.hardcoreban.common.storage.UnavailableStorage;
import sh.pcx.hardcoreban.common.webhook.DiscordWebhook;

/**
 * HardcoreBan for Spigot, Paper and Folia. Wires the platform layer, the settings and the
 * cached {@link BanService} together; game behaviour lives in {@link Enforcement}.
 *
 * <p>No library is downloaded at runtime: HikariCP is shaded and relocated into the jar, and
 * the JDBC drivers (sqlite-jdbc, mysql-connector-j) come with every Spigot and Paper server,
 * so the plugin starts offline.
 *
 * <p>The PCX service (api.pcx.sh) is only ever asked asynchronously and only tells admins
 * things; an unreachable, slow or blocked service changes nothing. {@link ServiceCheck} decides
 * when it is asked, and {@link #reload} applies the {@code service:} switches at once.
 */
public class HardcoreBanPlugin extends JavaPlugin {

    /** Milliseconds the storage thread gets to finish its current task on shutdown. */
    private static final long STOP_TIMEOUT_MS = 5000;
    /**
     * System property that points the PCX service client at another base URL: the unit tests use
     * a local stand-in, and the e2e servers a port where nothing listens.
     */
    public static final String SERVICE_URL_PROPERTY = "hardcoreban.service.url";
    /** How often the PCX service is asked again after start-up: every six hours, in ticks. */
    private static final long SERVICE_CHECK_TICKS = 6 * 60 * 60 * 20L;

    /**
     * @param problems       config values that were rejected
     * @param storageChanged the storage section changed; it applies after a restart
     * @param error          why the files could not be read, null on success
     */
    public record ReloadResult(List<String> problems, boolean storageChanged, String error) {
    }

    private Platform platform;
    private volatile PaperSettings settings;
    private volatile Messages messages;
    private BukkitLog log;
    private StorageThread storageThread;
    private BanService service;
    private Enforcement enforcement;
    private ReviveItems reviveItems;
    private Displays displays;
    private final CombatTracker combat = new CombatTracker(System::currentTimeMillis);
    private DiscordWebhook webhook;
    private volatile Bedrock bedrock = Bedrock.NONE;
    private AdminGui adminGui;
    private Placeholders placeholders;
    private Runnable unregisterExpansion;
    private ServiceClient serviceClient;
    private ServiceNotices serviceNotices;
    private ServiceCheck serviceCheck;
    private ErrorReports reports;
    /** Set when onDisable starts: work that finishes after this must not schedule anything. */
    private volatile boolean stopping;
    /** False while running on stand-in defaults because config.yml could not be read. */
    private boolean storageKnown = true;

    @Override
    public void onEnable() {
        stopping = false;
        log = new BukkitLog(getLogger(), () -> settings != null && settings.debug());
        // Remembers the plugin's last error for /hardcoreban report; sends nothing.
        reports = new ErrorReports(dataFolder(), System::currentTimeMillis);
        getLogger().addHandler(reports.handler());
        try {
            platform = Platform.create(this);
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, e.getMessage() + " - HardcoreBan is disabled and enforces no bans", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        ConfigFiles.Loaded loaded;
        try {
            // Never fails over a broken config.yml: that must not switch enforcement off.
            loaded = ConfigFiles.loadForStartup(dataFolder(), this::bundled);
        } catch (IOException e) {
            getLogger().severe("The plugin jar is damaged: " + e.getMessage()
                    + " - HardcoreBan is disabled and enforces no bans until it is replaced");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        settings = loaded.settings();
        messages = loaded.messages();
        storageKnown = loaded.storageKnown();
        if (loaded.fallback() != null) {
            logFallback(loaded.fallback());
        }
        loaded.notices().forEach(getLogger()::info);
        loaded.problems().forEach(problem -> getLogger().warning("config.yml: " + problem));

        StorageSettings storage = settings.storage();
        storageThread = new StorageThread("HardcoreBan-storage");
        BanStorage banStorage = storageKnown
                ? new SqlBanStorage(storage, dataFolder(), false, log::info)
                : new UnavailableStorage("config.yml cannot be read, so the database is unknown");
        service = new BanService(
                banStorage,
                storageThread,
                System::currentTimeMillis,
                log,
                new BanService.Options(false, storage.refreshIntervalMs(), storage.retryIntervalMs(), 0),
                settings.failClosed(),
                new PendingJournal(dataFolder().resolve(PendingJournal.FILE_NAME)));
        webhook = new DiscordWebhook(log);
        enforcement = new Enforcement(this);
        service.setListener(enforcement);
        service.start();
        storageThread.startMaintenance(service, 1000);

        registerRankPermissions();
        bedrock = Bedrock.detect(getServer().getPluginManager(), log);
        reviveItems = new ReviveItems(this);
        reviveItems.updateRecipe();
        getServer().getPluginManager().registerEvents(new PlayerListener(this, enforcement), this);
        getServer().getPluginManager().registerEvents(new ReviveItemListener(this), this);
        displays = new Displays(this);
        displays.startForOnlinePlayers();
        getServer().getPluginManager().registerEvents(new CombatListener(this, enforcement, combat), this);
        adminGui = new AdminGui(this);
        getServer().getPluginManager().registerEvents(adminGui, this);
        placeholders = new Placeholders(this);
        registerPlaceholderExpansion();
        HardcoreBanCommand command = new HardcoreBanCommand(this);
        PluginCommand pluginCommand = Objects.requireNonNull(getCommand("hardcoreban"), "plugin.yml command");
        pluginCommand.setExecutor(command);
        pluginCommand.setTabCompleter(command);
        platform.enableAsyncCompletion(this, command, HardcoreBanCommand.LABELS);
        getServer().getPluginManager().registerEvents(new ServiceNoticeListener(this), this);
        serviceClient = new ServiceClient(log, System.getProperty(SERVICE_URL_PROPERTY, ServiceClient.BASE_URL),
                getDescription().getVersion());
        serviceNotices = new ServiceNotices(log, () -> settings.service(), getDescription().getVersion(),
                minecraftVersion(), dataFolder());
        Scheduler scheduler = platform.scheduler();
        serviceCheck = new ServiceCheck(() -> settings.service(), this::askService,
                task -> scheduler.runGlobalTimer(task, SERVICE_CHECK_TICKS, SERVICE_CHECK_TICKS)::cancel);
        serviceCheck.apply();
        startMetrics();

        getLogger().info("HardcoreBan " + getDescription().getVersion() + " enabled on "
                + platform.type().displayName() + ", storage: "
                + (storageKnown ? storage.describe() : "NONE (config.yml cannot be read)"));
    }

    /** A broken config.yml: hard to miss in the console. */
    private void logFallback(String fallback) {
        getLogger().severe("****************************************************************");
        getLogger().severe(fallback);
        getLogger().severe("****************************************************************");
    }

    private void registerPlaceholderExpansion() {
        Plugin placeholderApi = getServer().getPluginManager().getPlugin("PlaceholderAPI");
        if (placeholderApi == null || !placeholderApi.isEnabled()) {
            return;
        }
        try {
            unregisterExpansion = HardcoreBanExpansion.register(this, placeholders);
            if (unregisterExpansion != null) {
                getLogger().info("Registered the PlaceholderAPI placeholders %hardcoreban_...%");
            } else {
                getLogger().warning("PlaceholderAPI did not accept the %hardcoreban_...% placeholders");
            }
        } catch (LinkageError | RuntimeException e) {
            getLogger().warning("Could not register the PlaceholderAPI placeholders: " + e);
        }
    }

    /**
     * Asks the PCX service what is new for HardcoreBan, unless {@code service:} switches every
     * part that needs it off. Off the main thread; the answer is logged by {@link ServiceNotices}
     * and a failure is one debug line. Any thread; returns at once.
     */
    private void askService() {
        if (stopping || !settings.service().checks()) {
            return;
        }
        ServiceClient client = serviceClient;
        ServiceNotices notices = serviceNotices;
        platform.scheduler().runAsync(() -> client.fetch().thenAccept(answer -> answer.ifPresent(notices::handle)));
    }

    /** The server's Minecraft version, {@code 26.3}: what the compatibility table is keyed by. */
    public String minecraftVersion() {
        return Versions.minecraftOf(getServer().getBukkitVersion());
    }

    /** The plugin's id on bstats.org (https://bstats.org/plugin/bukkit/HardcoreBan/35905). */
    private static final int BSTATS_ID = 35905;

    /**
     * Starts anonymous usage metrics. Server owners opt out for every plugin at once in
     * {@code plugins/bStats/config.yml}; bStats reads that file itself.
     *
     * <p>Metrics are never worth a failed start, so anything that goes wrong here is only noted in
     * the debug log. That includes bStats refusing to run from its original package, which is what
     * happens in the unit tests, where the classes are not relocated.
     */
    private void startMetrics() {
        try {
            new org.bstats.bukkit.Metrics(this, BSTATS_ID);
        } catch (LinkageError | RuntimeException e) {
            log.debug("Usage metrics are off: " + e);
        }
    }

    @Override
    public void onDisable() {
        stopping = true;
        if (unregisterExpansion != null) {
            try {
                unregisterExpansion.run();
            } catch (LinkageError | RuntimeException e) {
                getLogger().fine("Could not unregister the placeholders: " + e);
            }
            unregisterExpansion = null;
        }
        if (service != null) {
            // Nothing may be scheduled from the storage thread once the scheduler is gone.
            service.setListener(new BanService.Listener() { });
        }
        if (serviceCheck != null) {
            serviceCheck.stop();
        }
        if (platform != null) {
            platform.scheduler().cancelAll();
        }
        if (displays != null) {
            displays.stop();
        }
        combat.clearAll();
        if (reviveItems != null) {
            try {
                reviveItems.removeRecipe();
            } catch (RuntimeException e) {
                getLogger().fine("Could not remove the revive recipe: " + e);
            }
        }
        if (storageThread != null && !storageThread.stop(STOP_TIMEOUT_MS)) {
            getLogger().warning("The database thread did not finish within " + STOP_TIMEOUT_MS + " ms");
        }
        if (service != null) {
            service.close();
        }
        if (webhook != null) {
            // Gives messages already queued (a ban just before a restart) a moment to go out.
            webhook.close(2000);
            webhook = null;
        }
        if (serviceClient != null) {
            serviceClient.close();
        }
        if (reports != null) {
            getLogger().removeHandler(reports.handler());
        }
        if (platform != null) {
            platform.close();
        }
        storageThread = null;
    }

    /**
     * Re-reads config.yml and messages.yml. Everything but the storage section applies at
     * once; on failure the previous settings stay active.
     */
    public ReloadResult reload() {
        ConfigFiles.Loaded loaded;
        try {
            loaded = ConfigFiles.load(dataFolder(), this::bundled);
        } catch (IOException e) {
            getLogger().warning("Reload failed: " + e.getMessage());
            return new ReloadResult(List.of(), false, e.getMessage());
        }
        // Started without a usable config.yml: the database only opens after a restart.
        boolean storageChanged = !storageKnown || !loaded.settings().storage().equals(settings.storage());
        settings = loaded.settings();
        messages = loaded.messages();
        service.setFailClosed(settings.failClosed());
        registerRankPermissions();
        scheduler().runGlobal(reviveItems::updateRecipe);
        displays.settingsChanged();
        // Starts or stops the PCX service check to match service:, asking at once for a part switched on.
        if (serviceCheck != null) {
            serviceCheck.apply();
        }
        loaded.notices().forEach(getLogger()::info);
        loaded.problems().forEach(problem -> getLogger().warning("config.yml: " + problem));
        return new ReloadResult(loaded.problems(), storageChanged, null);
    }

    /**
     * Declares {@code hardcoreban.rank.<name>} for every configured rank with default false.
     * An undeclared permission defaults to operators, which would hand every rank to every op.
     */
    private void registerRankPermissions() {
        PluginManager manager = getServer().getPluginManager();
        for (RankSettings rank : settings.ranks()) {
            if (manager.getPermission(rank.permission()) == null) {
                manager.addPermission(new Permission(rank.permission(),
                        "HardcoreBan rank " + rank.name() + " (config.yml ranks)", PermissionDefault.FALSE));
            }
        }
    }

    private String bundled(String name) throws IOException {
        try (InputStream in = getResource(name)) {
            if (in == null) {
                throw new IOException(name + " is missing from the plugin jar");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Path dataFolder() {
        return getDataFolder().toPath();
    }

    // ------------------------------------------------------------------ accessors

    /** The ban cache and database. Safe to use from any thread. */
    public BanService service() {
        return service;
    }

    public Enforcement enforcement() {
        return enforcement;
    }

    /** Who is in combat, for the combat-log rule. */
    public CombatTracker combat() {
        return combat;
    }

    /** Action bar and boss bar. */
    public Displays displays() {
        return displays;
    }

    /** The revive item and its recipe. */
    public ReviveItems reviveItems() {
        return reviveItems;
    }

    /** The values of the %hardcoreban_...% placeholders. Any thread. */
    public Placeholders placeholders() {
        return placeholders;
    }

    /** The /hardcoreban gui menus. */
    public AdminGui adminGui() {
        return adminGui;
    }

    /** Bedrock players through Floodgate; {@link Bedrock#NONE} without it. Any thread. */
    public Bedrock bedrock() {
        return bedrock;
    }

    /** Replaces the Floodgate integration; for tests and for plugins that bridge Bedrock otherwise. */
    public void setBedrock(Bedrock bedrock) {
        this.bedrock = bedrock == null ? Bedrock.NONE : bedrock;
    }

    /** Discord webhook messages. */
    public DiscordWebhook webhook() {
        return webhook;
    }

    /** The PCX service client and its last answer. Any thread. */
    public ServiceClient serviceClient() {
        return serviceClient;
    }

    /** What the PCX service's answers mean for admins. Any thread. */
    public ServiceNotices serviceNotices() {
        return serviceNotices;
    }

    /** The last error and the error report waiting for its confirm. Any thread. */
    public ErrorReports reports() {
        return reports;
    }

    /** True once the plugin is being disabled. Any thread. */
    public boolean stopping() {
        return stopping;
    }

    public PaperSettings settings() {
        return settings;
    }

    public Messages messages() {
        return messages;
    }

    public Platform platform() {
        return platform;
    }

    public Scheduler scheduler() {
        return platform.scheduler();
    }

    public Text text() {
        return platform.text();
    }

    public PluginLog log() {
        return log;
    }
}
