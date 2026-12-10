package sh.pcx.hardcoreban.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.service.StorageThread;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.SqlBanStorage;
import sh.pcx.hardcoreban.common.storage.UnavailableStorage;

/**
 * HardcoreBan for Velocity: keeps banned players off the hardcore servers.
 *
 * <p>The proxy never writes. It reads the active-ban table the backend servers maintain in
 * the shared MySQL/MariaDB database into an in-memory cache (re-read every
 * {@code storage.refresh-interval-seconds}) and decides every connection from that cache, so
 * no connection waits for the database. Times are compared on the database clock, so a clock
 * difference between the proxy host and the backend hosts does not shorten or lengthen bans.
 *
 * <p>The id stays {@code hardcoreban-velocity}, so the data folder of 1.1.x is reused and its
 * config.yml is upgraded in place.
 */
@Plugin(
        id = "hardcoreban-velocity",
        name = "HardcoreBan",
        version = BuildConstants.VERSION,
        description = "Keeps hardcore-banned players off the hardcore servers",
        url = "https://github.com/pcxgg/hardcoreban",
        authors = {"PCX"})
public final class HardcoreBanVelocity {

    private static final long STOP_TIMEOUT_MS = 5000;

    /**
     * @param problems       config values that were rejected
     * @param storageChanged the storage section changed; it applies after a restart
     * @param error          why the file could not be read, null on success
     */
    public record ReloadResult(List<String> problems, boolean storageChanged, String error) {
    }

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final Slf4jLog log;

    private volatile ProxySettings settings;
    private volatile BanService service;
    private StorageThread storageThread;
    /** The JDBC driver and its class loader while storage type is mysql. */
    private JdbcDriverLoader.Loaded driver;
    /** False while running on stand-in defaults because config.yml could not be read. */
    private volatile boolean storageKnown = true;

    @Inject
    public HardcoreBanVelocity(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
        this.log = new Slf4jLog(logger, () -> settings != null && settings.debug());
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        ProxyConfigFiles.Loaded loaded;
        try {
            // Never fails over a broken config.yml: that must not switch enforcement off.
            loaded = ProxyConfigFiles.loadForStartup(dataDirectory, bundledConfig());
        } catch (IOException e) {
            logger.error("The plugin jar is damaged: {} - HardcoreBan enforces no bans on this proxy until it "
                    + "is replaced", e.getMessage());
            return;
        }
        settings = loaded.settings();
        storageKnown = loaded.storageKnown();
        if (loaded.fallback() != null) {
            logger.error("****************************************************************");
            logger.error(loaded.fallback());
            logger.error("****************************************************************");
        }
        loaded.notices().forEach(logger::info);
        loaded.problems().forEach(problem -> logger.warn("config.yml: {}", problem));

        StorageSettings storage = settings.storage();
        if (!storageKnown) {
            // No database to read: the ban list stays unknown and fail-closed refuses connections.
            storageThread = new StorageThread("HardcoreBan-storage");
            BanService bans = new BanService(
                    new UnavailableStorage("config.yml cannot be read, so the database is unknown"),
                    storageThread,
                    System::currentTimeMillis,
                    log,
                    new BanService.Options(true, storage.refreshIntervalMs(), storage.retryIntervalMs(), 0),
                    true,
                    null);
            bans.start();
            storageThread.startMaintenance(bans, 1000);
            service = bans;
        } else if (storage.type() == StorageType.MYSQL) {
            storageThread = new StorageThread("HardcoreBan-storage");
            BanStorage bansStorage;
            try {
                // Velocity ships no JDBC driver: the plugin bundles MariaDB Connector/J as a jar
                // of its own, or uses the one the owner put in driver/.
                driver = JdbcDriverLoader.load(dataDirectory, HardcoreBanVelocity.class.getClassLoader(),
                        BuildConstants.DRIVER_JAR, logger::warn);
                logger.info(driver.describe());
                bansStorage = new SqlBanStorage(storage, dataDirectory, true, log::info, driver.driver());
            } catch (IOException | RuntimeException | LinkageError e) {
                logger.error("No JDBC driver could be loaded, so the ban list cannot be read: {}", e.toString());
                bansStorage = new UnavailableStorage("no JDBC driver could be loaded: " + e.getMessage());
            }
            BanService bans = new BanService(
                    bansStorage,
                    storageThread,
                    System::currentTimeMillis,
                    log,
                    new BanService.Options(true, storage.refreshIntervalMs(), storage.retryIntervalMs(),
                            settings.staleAfterMs()),
                    settings.failClosed(),
                    null);
            bans.start();
            storageThread.startMaintenance(bans, 1000);
            service = bans;
            logger.info("HardcoreBan {} enabled: protecting {} using {}", BuildConstants.VERSION,
                    describeServers(settings), storage.describe());
        } else {
            logger.warn("HardcoreBan {} is not enforcing bans on this proxy: storage.type is none. Proxy "
                    + "enforcement needs the MySQL/MariaDB database your backend servers use; with SQLite "
                    + "each backend server enforces its own bans.", BuildConstants.VERSION);
        }

        proxy.getEventManager().register(this,
                new ServerConnectListener(new ConnectGate(this::settings, this::service), this::settings, log,
                        proxy::getServer));
        CommandMeta meta = proxy.getCommandManager().metaBuilder("vhardcoreban")
                .aliases("vhcb")
                .plugin(this)
                .build();
        proxy.getCommandManager().register(meta, new ProxyCommand(this));
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (storageThread != null && !storageThread.stop(STOP_TIMEOUT_MS)) {
            logger.warn("The database thread did not finish within {} ms", STOP_TIMEOUT_MS);
        }
        if (service != null) {
            service.close();
        }
        storageThread = null;
        if (driver != null) {
            try {
                driver.close();
            } catch (IOException e) {
                logger.warn("Could not close the JDBC driver's class loader: {}", e.getMessage());
            }
            driver = null;
        }
    }

    /** Re-reads config.yml. Everything but the storage section applies at once. */
    public ReloadResult reload() {
        ProxyConfigFiles.Loaded loaded;
        try {
            loaded = ProxyConfigFiles.load(dataDirectory, bundledConfig());
        } catch (IOException e) {
            logger.warn("Reload failed: {}", e.getMessage());
            return new ReloadResult(List.of(), false, e.getMessage());
        }
        // Started without a usable config.yml: the database only opens after a restart.
        boolean storageChanged = settings == null || !storageKnown
                || !loaded.settings().storage().equals(settings.storage());
        settings = loaded.settings();
        BanService bans = service;
        if (bans != null) {
            bans.setFailClosed(settings.failClosed());
        }
        loaded.notices().forEach(logger::info);
        loaded.problems().forEach(problem -> logger.warn("config.yml: {}", problem));
        return new ReloadResult(loaded.problems(), storageChanged, null);
    }

    private String bundledConfig() throws IOException {
        try (InputStream in = HardcoreBanVelocity.class.getClassLoader().getResourceAsStream(ProxyConfigFiles.CONFIG)) {
            if (in == null) {
                throw new IOException(ProxyConfigFiles.CONFIG + " is missing from the plugin jar");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String describeServers(ProxySettings settings) {
        return settings.hardcoreServers().isEmpty()
                ? "no servers (hardcore-servers is empty)"
                : String.join(", ", settings.hardcoreServers()).toLowerCase(Locale.ROOT);
    }

    /** The settings in force; null only if config.yml could not be read at startup. */
    public ProxySettings settings() {
        return settings;
    }

    /** The ban cache, or null while the proxy enforces nothing (storage type none). */
    public BanService service() {
        return service;
    }
}
