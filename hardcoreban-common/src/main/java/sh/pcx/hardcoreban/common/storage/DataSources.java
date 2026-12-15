package sh.pcx.hardcoreban.common.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Predicate;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;

/** Builds the HikariCP pool for a {@link StorageSettings}. */
public final class DataSources {

    // Plain literals: Spigot, Paper and Folia provide the drivers themselves. The Velocity jar
    // bundles MariaDB Connector/J unmodified, as a jar of its own that it loads in a class loader
    // of its own, and passes the driver in (create with a Driver).
    static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    static final String MARIADB_DRIVER = "org.mariadb.jdbc.Driver";
    static final String LEGACY_MYSQL_DRIVER = "com.mysql.jdbc.Driver";
    /** The drivers storage type mysql can use, in the order they are tried. */
    public static final List<String> MYSQL_DRIVERS = List.of(MYSQL_DRIVER, MARIADB_DRIVER, LEGACY_MYSQL_DRIVER);
    private static final String SQLITE_DRIVER = "org.sqlite.JDBC";

    /** How long a SQLite statement waits for a lock another connection holds. */
    static final int SQLITE_BUSY_TIMEOUT_MS = 5_000;
    private static final long SQLITE_BUSY_RETRY_MS = 20;

    private DataSources() {
    }

    public static SqlDialect dialect(StorageSettings settings) {
        return settings.type() == StorageType.SQLITE ? SqlDialect.SQLITE : SqlDialect.MYSQL;
    }

    /**
     * @param dataFolder base for a relative SQLite file name
     * @throws StorageException if the pool cannot be created (driver missing, server down,
     *                          bad credentials); nothing is left open in that case
     */
    public static HikariDataSource create(StorageSettings settings, Path dataFolder, String poolName)
            throws StorageException {
        return create(settings, dataFolder, poolName, driverLoaders(), null);
    }

    /**
     * {@link #create(StorageSettings, Path, String)} for storage type mysql with a driver the caller
     * loaded itself, as the Velocity plugin does with the MariaDB driver it bundles in a class
     * loader of its own. Null looks for one on the server, as the method without it does.
     */
    public static HikariDataSource create(StorageSettings settings, Path dataFolder, String poolName,
                                          Driver bundled) throws StorageException {
        return create(settings, dataFolder, poolName, driverLoaders(), bundled);
    }

    /** {@link #create(StorageSettings, Path, String)} with the class loaders to find a MySQL driver in. */
    static HikariDataSource create(StorageSettings settings, Path dataFolder, String poolName,
                                   List<ClassLoader> driverLoaders) throws StorageException {
        return create(settings, dataFolder, poolName, driverLoaders, null);
    }

    private static HikariDataSource create(StorageSettings settings, Path dataFolder, String poolName,
                                           List<ClassLoader> driverLoaders, Driver bundled) throws StorageException {
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setConnectionTimeout(settings.connectionTimeoutMs());
        // Fail fast in the constructor when the database is unreachable; BanService retries.
        config.setInitializationFailTimeout(settings.connectionTimeoutMs());

        switch (settings.type()) {
            case SQLITE -> {
                Path file = dataFolder.resolve(settings.sqliteFile()).toAbsolutePath();
                try {
                    Files.createDirectories(file.getParent());
                } catch (IOException e) {
                    throw new StorageException("Cannot create " + file.getParent() + ": " + e.getMessage(), e);
                }
                config.setDriverClassName(SQLITE_DRIVER);
                config.setJdbcUrl("jdbc:sqlite:" + file);
                // SQLite has a single writer; one connection avoids SQLITE_BUSY within this
                // plugin. Another process on the file (a second server, a tool, a backup) is
                // waited for: the driver sets the busy timeout first thing on a new connection.
                config.setMaximumPoolSize(1);
                config.addDataSourceProperty("busy_timeout", String.valueOf(SQLITE_BUSY_TIMEOUT_MS));
                // A transaction takes the write lock at BEGIN, where the busy timeout applies. A
                // deferred one that has read first fails at once with SQLITE_BUSY when it then
                // writes while another connection holds the lock.
                config.addDataSourceProperty("transaction_mode", "IMMEDIATE");
                // WAL is set once the pool is up (useWal), not as a connection property: the
                // switch does not wait for the busy timeout.
            }
            case MYSQL -> {
                // The driver is picked here, by name, from what the server ships: the relocated
                // HikariCP then loads that class itself instead of asking DriverManager, and a
                // server without one gets a message that says what to do. A proxy passes the
                // driver it loaded itself (bundled), which no class loader here can see.
                String driverName = bundled != null ? bundled.getClass().getName() : mysqlDriver(loadable(driverLoaders));
                if (driverName == null) {
                    throw new StorageException(noMysqlDriverMessage());
                }
                String url = mysqlUrl(driverName, settings);
                Properties properties = mysqlProperties(driverName, settings);
                if (bundled != null) {
                    config.setDataSource(new DriverDataSource(bundled, url, properties));
                } else {
                    config.setDriverClassName(driverName);
                    config.setJdbcUrl(url);
                    config.setDataSourceProperties(properties);
                }
                // HikariCP passes these to the driver, or to the data source's getConnection.
                config.setUsername(settings.username());
                config.setPassword(settings.password());
                // A ban plugin issues a handful of queries a minute: a small pool that may
                // shrink to one idle connection is plenty.
                config.setMaximumPoolSize(settings.poolSize());
                config.setMinimumIdle(1);
                config.setKeepaliveTime(120_000);
            }
            case NONE -> throw new StorageException("No storage is configured");
        }

        HikariDataSource source;
        try {
            source = new HikariDataSource(config);
        } catch (RuntimeException e) {
            throw new StorageException(cannotConnect(settings, e), e);
        }
        if (settings.type() == StorageType.SQLITE) {
            try (Connection connection = source.getConnection()) {
                useWal(connection);
            } catch (SQLException | RuntimeException e) {
                source.close();
                throw new StorageException("Cannot connect to " + settings.describe() + ": " + rootMessage(e), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                source.close();
                throw new StorageException("Interrupted while opening " + settings.describe(), e);
            }
        }
        return source;
    }

    /** The JDBC URL for {@code driver}: MariaDB's driver takes jdbc:mysql: only with an extra option. */
    static String mysqlUrl(String driver, StorageSettings settings) {
        return (isMariadb(driver) ? "jdbc:mariadb://" : "jdbc:mysql://") + settings.host() + ":" + settings.port()
                + "/" + settings.database();
    }

    /**
     * The connection properties for {@code driver}: TLS as {@code ssl} and {@code ssl-verify} say
     * (each driver names the modes its own way), UTF-8, the time-outs, then the owner's own
     * {@code storage.mysql.properties}, which win.
     *
     * <p>With {@code ssl} and {@code ssl-verify} (the default) the server's certificate is checked
     * against Java's trusted authorities, or the trust store the owner names in the properties
     * (MariaDB's {@code serverSslCert}, Connector/J's {@code trustCertificateKeyStoreUrl}), and its
     * name against {@code host}: MariaDB's {@code verify-full}, Connector/J's {@code VERIFY_IDENTITY}.
     * Connector/J 5 checks the certificate but cannot check the name. With {@code ssl-verify: false}
     * the connection is encrypted and nothing is checked, so whoever can intercept the traffic can
     * pose as the database.
     */
    static Properties mysqlProperties(String driver, StorageSettings settings) {
        boolean ssl = settings.ssl();
        boolean verify = ssl && settings.sslVerify();
        Properties properties = new Properties();
        if (isMariadb(driver)) {
            properties.setProperty("sslMode", !ssl ? "disable" : verify ? "verify-full" : "trust");
        } else if (!driver.equals(MYSQL_DRIVER) && driver.equals(LEGACY_MYSQL_DRIVER)) {
            // Connector/J 5 knows no sslMode. (On Spigot the legacy name reads as MYSQL_DRIVER, which
            // CraftBukkit rewrites it to; that is why MYSQL_DRIVER is ruled out first.)
            properties.setProperty("useSSL", String.valueOf(ssl));
            properties.setProperty("requireSSL", String.valueOf(ssl));
            properties.setProperty("verifyServerCertificate", String.valueOf(verify));
        } else {
            properties.setProperty("sslMode", !ssl ? "DISABLED" : verify ? "VERIFY_IDENTITY" : "REQUIRED");
        }
        properties.setProperty("characterEncoding", "UTF-8");
        properties.setProperty("connectTimeout", String.valueOf(settings.connectionTimeoutMs()));
        properties.setProperty("socketTimeout", "30000");
        for (Map.Entry<String, String> property : settings.properties().entrySet()) {
            properties.setProperty(property.getKey(), property.getValue());
        }
        return properties;
    }

    static boolean isMariadb(String driver) {
        return driver.equals(MARIADB_DRIVER);
    }

    /** What to tell the owner when the server has none of {@link #MYSQL_DRIVERS}. */
    static String noMysqlDriverMessage() {
        return noMysqlDriverMessage(MYSQL_DRIVERS);
    }

    static String noMysqlDriverMessage(List<String> drivers) {
        // Distinct: CraftBukkit rewrites the string com.mysql.jdbc.Driver in plugin classes to
        // com.mysql.cj.jdbc.Driver, so on Spigot the last name repeats the first.
        return "No MySQL/MariaDB JDBC driver found on this server (looked for "
                + String.join(", ", drivers.stream().distinct().toList())
                + "). Put mysql-connector-j or the MariaDB connector in the server's libraries, or set"
                + " storage.type to sqlite in config.yml.";
    }

    /** The first of {@link #MYSQL_DRIVERS} that is {@code available}, or null when none is. */
    static String mysqlDriver(Predicate<String> available) {
        for (String driver : MYSQL_DRIVERS) {
            if (available.test(driver)) {
                return driver;
            }
        }
        return null;
    }

    /**
     * Whether one of {@code loaders} can load a class by that name. Nothing is initialised: the
     * driver registers itself once HikariCP loads it.
     */
    static Predicate<String> loadable(List<ClassLoader> loaders) {
        return name -> {
            for (ClassLoader loader : loaders) {
                try {
                    Class.forName(name, false, loader);
                    return true;
                } catch (ClassNotFoundException | LinkageError e) {
                    // not in this loader; try the next
                }
            }
            return false;
        };
    }

    /**
     * This class's loader (on a server the plugin's, which sees the server's libraries; on
     * Velocity the plugin's, which holds the relocated driver), then the thread's.
     */
    private static List<ClassLoader> driverLoaders() {
        List<ClassLoader> loaders = new ArrayList<>(2);
        loaders.add(DataSources.class.getClassLoader());
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        if (context != null && context != loaders.get(0)) {
            loaders.add(context);
        }
        return loaders;
    }

    /**
     * Switches the SQLite file to WAL, which lets readers (a backup, another tool) work while the
     * plugin writes. The mode is stored in the file, so every later connection uses it.
     *
     * <p>The switch does not wait for the busy timeout: while another connection opens the same
     * file at that moment it fails at once with SQLITE_BUSY. It is retried for as long as the
     * busy timeout would have waited.
     */
    static void useWal(Connection connection) throws SQLException, InterruptedException {
        long deadline = System.nanoTime() + SQLITE_BUSY_TIMEOUT_MS * 1_000_000L;
        try (Statement statement = connection.createStatement()) {
            while (true) {
                try {
                    statement.execute("PRAGMA journal_mode = WAL");
                    return;
                } catch (SQLException e) {
                    if (!isBusy(e) || System.nanoTime() - deadline > 0) {
                        throw e;
                    }
                    Thread.sleep(SQLITE_BUSY_RETRY_MS);
                }
            }
        }
    }

    /** SQLITE_BUSY, with or without an extended result code. */
    static boolean isBusy(SQLException e) {
        return (e.getErrorCode() & 0xff) == 5 || (e.getMessage() != null && e.getMessage().contains("SQLITE_BUSY"));
    }

    /** Where the storage settings, ssl-verify and the trust store included, are explained. */
    static final String STORAGE_DOCS = "https://docs.pcx.sh/hardcoreban/";

    private static final java.util.regex.Pattern CERTIFICATE_TEXT = java.util.regex.Pattern.compile(
            "(?i)PKIX|certificate|trust anchor|identity verification");

    /**
     * Why the database could not be reached, for the console. A refusal because the server's
     * certificate does not verify (with ssl and ssl-verify on) is first said in plain words, with
     * what to do, and then the driver's own text.
     */
    static String cannotConnect(StorageSettings settings, Throwable error) {
        String driverText = rootMessage(error);
        if (!settings.ssl() || !settings.sslVerify() || !isCertificateFailure(error)) {
            return "Cannot connect to " + settings.describe() + ": " + driverText;
        }
        return "Cannot connect to " + settings.describe() + ": the database server's certificate could not be "
                + "verified, so the connection was refused. With storage.mysql.ssl-verify: true the certificate "
                + "must come from an authority Java trusts, or from the trust store given in "
                + "storage.mysql.properties (trustCertificateKeyStoreUrl for MySQL Connector/J, serverSslCert for "
                + "MariaDB Connector/J), and it must be issued for storage.mysql.host (" + settings.host() + "). "
                + "Give the trust store or the right host name, or set ssl-verify: false to connect encrypted "
                + "without the check. See " + STORAGE_DOCS + " (Storage). The driver said: "
                + sentence(driverText);
    }

    /** Whether a TLS certificate check failed somewhere in {@code error}'s causes. */
    static boolean isCertificateFailure(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof java.security.cert.CertificateException
                    || t instanceof java.security.cert.CertPathValidatorException
                    || t instanceof java.security.cert.CertPathBuilderException
                    || t instanceof javax.net.ssl.SSLPeerUnverifiedException
                    || t.getMessage() != null && CERTIFICATE_TEXT.matcher(t.getMessage()).find()) {
                return true;
            }
        }
        return false;
    }

    /** {@code text} ending in a full stop (or another sentence end). */
    public static String sentence(String text) {
        String trimmed = text.strip();
        if (trimmed.isEmpty() || trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?")) {
            return trimmed;
        }
        return trimmed + ".";
    }

    static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return message == null ? root.getClass().getSimpleName() : message.strip();
    }
}
