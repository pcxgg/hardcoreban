package sh.pcx.hardcoreban.common.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;

/** Builds the HikariCP pool for a {@link StorageSettings}. */
public final class DataSources {

    // Plain literals on purpose: the Velocity jar shades and relocates the MySQL driver, and
    // the relocation rewrites these constants along with the classes. Spigot, Paper and Folia
    // provide the drivers themselves, so nothing is relocated there.
    static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    static final String MARIADB_DRIVER = "org.mariadb.jdbc.Driver";
    static final String LEGACY_MYSQL_DRIVER = "com.mysql.jdbc.Driver";
    /** The drivers storage type mysql can use, in the order they are tried. */
    static final List<String> MYSQL_DRIVERS = List.of(MYSQL_DRIVER, MARIADB_DRIVER, LEGACY_MYSQL_DRIVER);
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
        return create(settings, dataFolder, poolName, driverLoaders());
    }

    /** {@link #create(StorageSettings, Path, String)} with the class loaders to find a MySQL driver in. */
    static HikariDataSource create(StorageSettings settings, Path dataFolder, String poolName,
                                   List<ClassLoader> driverLoaders) throws StorageException {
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
                // server without one gets a message that says what to do.
                String driver = mysqlDriver(loadable(driverLoaders));
                if (driver == null) {
                    throw new StorageException(noMysqlDriverMessage());
                }
                boolean mariadb = driver.equals(MARIADB_DRIVER);
                config.setDriverClassName(driver);
                // MariaDB's driver takes jdbc:mysql: only with an extra option; it speaks to MySQL too.
                config.setJdbcUrl((mariadb ? "jdbc:mariadb://" : "jdbc:mysql://") + settings.host() + ":"
                        + settings.port() + "/" + settings.database());
                config.setUsername(settings.username());
                config.setPassword(settings.password());
                // A ban plugin issues a handful of queries a minute: a small pool that may
                // shrink to one idle connection is plenty.
                config.setMaximumPoolSize(settings.poolSize());
                config.setMinimumIdle(1);
                config.setKeepaliveTime(120_000);
                // Encrypted without certificate checks when ssl is on; MariaDB's driver names the
                // same modes differently.
                config.addDataSourceProperty("sslMode", mariadb ? (settings.ssl() ? "trust" : "disable")
                        : (settings.ssl() ? "REQUIRED" : "DISABLED"));
                config.addDataSourceProperty("characterEncoding", "UTF-8");
                config.addDataSourceProperty("connectTimeout", String.valueOf(settings.connectionTimeoutMs()));
                config.addDataSourceProperty("socketTimeout", "30000");
                // User-supplied properties win over the defaults above.
                for (Map.Entry<String, String> property : settings.properties().entrySet()) {
                    config.addDataSourceProperty(property.getKey(), property.getValue());
                }
            }
            case NONE -> throw new StorageException("No storage is configured");
        }

        HikariDataSource source;
        try {
            source = new HikariDataSource(config);
        } catch (RuntimeException e) {
            throw new StorageException("Cannot connect to " + settings.describe() + ": " + rootMessage(e), e);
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

    static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return message == null ? root.getClass().getSimpleName() : message.strip();
    }
}
