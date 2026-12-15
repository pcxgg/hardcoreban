package sh.pcx.hardcoreban.common.config;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The {@code storage:} section, shared by the Paper and Velocity configs.
 *
 * @param type                 backend
 * @param sqliteFile           file name inside the plugin data folder, or an absolute path
 * @param ssl                  require TLS to the MySQL/MariaDB server
 * @param sslVerify            with {@code ssl}: check the server's certificate and that it was issued
 *                             for {@code host} (MariaDB verify-full, MySQL VERIFY_IDENTITY); false
 *                             encrypts without checking who answers
 * @param properties           extra JDBC driver properties, passed through verbatim
 * @param tablePrefix          prefix of every table the plugin creates
 * @param poolSize             maximum pooled connections (MySQL/MariaDB; SQLite always uses 1)
 * @param connectionTimeoutMs  how long to wait for a connection before a query fails
 * @param refreshIntervalMs    how often the ban cache is re-read from a shared database
 * @param retryIntervalMs      pause between reconnect / write retries while the database is down
 */
public record StorageSettings(StorageType type, String sqliteFile, String host, int port,
                              String database, String username, String password, boolean ssl,
                              boolean sslVerify,
                              Map<String, String> properties, String tablePrefix, int poolSize,
                              long connectionTimeoutMs, long refreshIntervalMs,
                              long retryIntervalMs) {

    public static final String DEFAULT_TABLE_PREFIX = "hardcoreban_";
    private static final Pattern TABLE_PREFIX = Pattern.compile("[A-Za-z0-9_]{0,32}");

    public StorageSettings {
        properties = Map.copyOf(properties);
    }

    /**
     * @param defaultType  type used when {@code storage.type} is absent or invalid
     * @param allowed      types this platform supports
     * @param defaultRefreshSeconds platform default for {@code storage.refresh-interval-seconds}
     * @param sslVerifySince the {@code config-version} that introduced {@code storage.mysql.ssl-verify}
     */
    public static StorageSettings read(ConfigReader reader, StorageType defaultType,
                                       Set<StorageType> allowed, int defaultRefreshSeconds, int sslVerifySince) {
        StorageType type = parseType(reader, defaultType, allowed);
        boolean ssl = reader.bool("storage.mysql.ssl", false);
        boolean sslVerify = readSslVerify(reader, ssl, sslVerifySince);

        String prefix = reader.string("storage.table-prefix", DEFAULT_TABLE_PREFIX);
        if (!TABLE_PREFIX.matcher(prefix).matches()) {
            reader.problem("storage.table-prefix: '" + prefix + "' may only contain letters, digits and "
                    + "underscores (max 32), using '" + DEFAULT_TABLE_PREFIX + "'");
            prefix = DEFAULT_TABLE_PREFIX;
        }

        String sqliteFile = reader.string("storage.sqlite.file", "bans.db").trim();
        if (sqliteFile.isEmpty()) {
            reader.problem("storage.sqlite.file: empty, using 'bans.db'");
            sqliteFile = "bans.db";
        }

        return new StorageSettings(
                type,
                sqliteFile,
                reader.string("storage.mysql.host", "localhost").trim(),
                reader.integer("storage.mysql.port", 3306, 1, 65535),
                reader.string("storage.mysql.database", "minecraft").trim(),
                reader.string("storage.mysql.username", "root"),
                reader.string("storage.mysql.password", ""),
                ssl,
                sslVerify,
                reader.stringMap("storage.mysql.properties"),
                prefix,
                reader.integer("storage.pool.maximum-size", 2, 1, 16),
                reader.integer("storage.pool.connection-timeout-ms", 5000, 250, 60_000),
                reader.integer("storage.refresh-interval-seconds", defaultRefreshSeconds, 1, 3600) * 1000L,
                reader.integer("storage.retry-interval-seconds", 10, 1, 3600) * 1000L);
    }

    /**
     * {@code storage.mysql.ssl-verify}. A file without it that was written before the version that
     * introduced it (a config.yml the upgrade could not rewrite, or the last-good copy an older
     * version saved) connects as that version did, unverified, and with ssl on says so every
     * start: an upgrade never switches verification on for a server that had ssl. A file at that
     * version or later (or without a version) gets the default, true.
     */
    private static boolean readSslVerify(ConfigReader reader, boolean ssl, int since) {
        Integer version = reader.configVersion();
        // A file with no config-version, or one that is not a whole number, is an older file whose
        // version line was removed or mangled by hand: it predates the setting too. Treating it as
        // current would switch the certificate check on for an install that had ssl on before,
        // and a fail-closed server would then refuse every login.
        boolean predates = version == null || version < since;
        if (predates && ssl && !reader.has("storage.mysql.ssl-verify")) {
            reader.problem("storage.mysql.ssl is on, but this config.yml (" + (version == null ? "no config-version" : "config-version " + version) + ") predates "
                    + "storage.mysql.ssl-verify, so the database server's certificate is NOT checked, as before. "
                    + "Add ssl-verify: true under storage.mysql to check it, or ssl-verify: false to keep it as it is "
                    + "without this warning.");
        }
        // Only an older file that already had ssl on keeps its unverified connection.
        return reader.bool("storage.mysql.ssl-verify", !(predates && ssl));
    }

    private static StorageType parseType(ConfigReader reader, StorageType def, Set<StorageType> allowed) {
        String raw = reader.string("storage.type", def.name()).trim().toLowerCase(Locale.ROOT);
        StorageType type = switch (raw) {
            case "sqlite" -> StorageType.SQLITE;
            case "mysql", "mariadb" -> StorageType.MYSQL;
            case "none", "disabled", "off", "false" -> StorageType.NONE;
            default -> null;
        };
        if (type == null) {
            reader.problem("storage.type: '" + raw + "' is not one of " + names(allowed) + ", using "
                    + def.name().toLowerCase(Locale.ROOT));
            return def;
        }
        if (!allowed.contains(type)) {
            reader.problem("storage.type: '" + raw + "' is not supported here (allowed: " + names(allowed)
                    + "), using " + def.name().toLowerCase(Locale.ROOT));
            return def;
        }
        return type;
    }

    private static String names(Set<StorageType> types) {
        return types.stream().map(t -> t.name().toLowerCase(Locale.ROOT)).sorted().toList().toString();
    }

    public String table(String name) {
        return tablePrefix + name;
    }

    /** A description safe to log: never includes the password. */
    public String describe() {
        return switch (type) {
            case SQLITE -> "SQLite (" + sqliteFile + ")";
            case MYSQL -> "MySQL/MariaDB (" + username + "@" + host + ":" + port + "/" + database
                    + (ssl ? (sslVerify ? ", TLS verified" : ", TLS NOT verified") : "") + ")";
            case NONE -> "none";
        };
    }
}
