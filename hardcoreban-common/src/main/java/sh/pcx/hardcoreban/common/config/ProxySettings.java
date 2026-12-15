package sh.pcx.hardcoreban.common.config;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import sh.pcx.hardcoreban.common.time.BanDuration;
import sh.pcx.hardcoreban.common.time.DurationParser;

/**
 * The Velocity plugin's {@code config.yml}, validated.
 *
 * @param hardcoreServers lower-cased names of the backend servers that banned players may
 *                        not connect to
 * @param failClosed      deny connections to those servers while the ban list is unknown
 * @param staleAfterMs    how old the last successful database read may be before the ban
 *                        list counts as unknown
 * @param redirectServer  server to send players to instead of refusing them, empty for none
 * @param redirected      chat message for a banned player who was sent there instead
 */
public record ProxySettings(Set<String> hardcoreServers, boolean failClosed, long staleAfterMs,
                            boolean debug, String titleBanned, String subtitleBanned,
                            String chatBanned, String unavailable, StorageSettings storage,
                            String redirectServer, String redirected) {

    public static final int CONFIG_VERSION = 3;

    /** The {@code config-version} that introduced {@code storage.mysql.ssl-verify} (2.1.2). */
    public static final int SSL_VERIFY_SINCE = 3;

    public static final String DEFAULT_TITLE = "<red>Hardcore Mode Banned";
    public static final String DEFAULT_SUBTITLE = "<yellow>Ban expires in {time}";
    public static final String DEFAULT_CHAT = "<red>You cannot connect to the hardcore server for {time}.";
    public static final String DEFAULT_UNAVAILABLE =
            "<red>The hardcore ban list is unavailable right now. Please try again shortly.";
    public static final String DEFAULT_REDIRECTED =
            "<red>You are banned from hardcore mode for <time>, so you were sent to <server>.";

    public static ProxySettings read(ConfigReader reader) {
        List<String> names = reader.stringList("hardcore-servers", List.of());
        Set<String> servers = new LinkedHashSet<>();
        for (String name : names) {
            if (!name.isBlank()) {
                servers.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }

        StorageSettings storage = StorageSettings.read(reader, StorageType.NONE,
                Set.of(StorageType.MYSQL, StorageType.NONE, StorageType.SQLITE), 10, SSL_VERIFY_SINCE);
        if (storage.type() == StorageType.SQLITE) {
            // Handled by the plugin with a clear startup message; not a config error as such.
            storage = withType(storage, StorageType.NONE);
            reader.problem("storage.type: sqlite cannot be shared with a proxy. With SQLite the Paper "
                    + "server enforces bans on its own; proxy enforcement stays off");
        }
        if (storage.type() == StorageType.MYSQL && servers.isEmpty()) {
            reader.problem("hardcore-servers: empty, so the proxy has nothing to protect");
        }

        BanDuration stale;
        String staleText = reader.string("stale-after", "2m");
        try {
            stale = DurationParser.parse(staleText);
            if (stale.isPermanent()) {
                throw new IllegalArgumentException("'permanent' is not allowed here");
            }
        } catch (IllegalArgumentException e) {
            reader.problem("stale-after: " + e.getMessage() + ", using 2m");
            stale = DurationParser.parse("2m");
        }
        long staleMs = stale.toMillis();
        if (staleMs < storage.refreshIntervalMs() * 2) {
            reader.problem("stale-after: shorter than two refresh intervals, using "
                    + (storage.refreshIntervalMs() * 2 / 1000) + "s");
            staleMs = storage.refreshIntervalMs() * 2;
        }

        String redirect = reader.string("redirect-server", "").trim();
        if (!redirect.isEmpty() && servers.contains(redirect.toLowerCase(Locale.ROOT))) {
            reader.problem("redirect-server: '" + redirect + "' is one of the hardcore-servers; banned players "
                    + "are refused instead");
            redirect = "";
        }

        return new ProxySettings(
                Set.copyOf(servers),
                reader.bool("fail-closed", true),
                staleMs,
                reader.bool("debug", false),
                reader.string("messages.title-banned", DEFAULT_TITLE),
                reader.string("messages.subtitle-banned", DEFAULT_SUBTITLE),
                reader.string("messages.chat-banned", DEFAULT_CHAT),
                reader.string("messages.unavailable", DEFAULT_UNAVAILABLE),
                storage,
                redirect,
                reader.string("messages.redirected", DEFAULT_REDIRECTED));
    }

    private static StorageSettings withType(StorageSettings s, StorageType type) {
        return new StorageSettings(type, s.sqliteFile(), s.host(), s.port(), s.database(), s.username(),
                s.password(), s.ssl(), s.sslVerify(), s.properties(), s.tablePrefix(), s.poolSize(),
                s.connectionTimeoutMs(), s.refreshIntervalMs(), s.retryIntervalMs());
    }

    public boolean isHardcoreServer(String serverName) {
        return serverName != null && hardcoreServers.contains(serverName.toLowerCase(Locale.ROOT));
    }
}
