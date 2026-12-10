package sh.pcx.hardcoreban.common.storage;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * A {@link DataSource} over one {@link Driver} instance, for HikariCP when the driver lives in a
 * class loader HikariCP cannot see (the Velocity plugin's bundled MariaDB driver). Connections come
 * straight from {@link Driver#connect}, never from {@link java.sql.DriverManager}, so another
 * plugin's driver for the same URL is never picked up instead.
 */
final class DriverDataSource implements DataSource {

    private final Driver driver;
    private final String url;
    private final Properties properties;
    private volatile int loginTimeoutSeconds;

    /**
     * @param properties connection properties; the user name and password are added by
     *                   {@link #getConnection(String, String)}, or taken from here as
     *                   {@code user} and {@code password}
     */
    DriverDataSource(Driver driver, String url, Properties properties) {
        this.driver = driver;
        this.url = url;
        this.properties = new Properties();
        this.properties.putAll(properties);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return connect(properties);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        Properties withLogin = new Properties();
        withLogin.putAll(properties);
        if (username != null) {
            withLogin.setProperty("user", username);
        }
        if (password != null) {
            withLogin.setProperty("password", password);
        }
        return connect(withLogin);
    }

    private Connection connect(Properties info) throws SQLException {
        Connection connection = driver.connect(url, info);
        if (connection == null) {
            // Driver#connect returns null for a URL it does not take.
            throw new SQLException(driver.getClass().getName() + " does not accept " + url);
        }
        return connection;
    }

    @Override
    public PrintWriter getLogWriter() {
        return null;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        // nothing to log
    }

    @Override
    public void setLoginTimeout(int seconds) {
        loginTimeoutSeconds = seconds;
    }

    @Override
    public int getLoginTimeout() {
        return loginTimeoutSeconds;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        if (type.isInstance(this)) {
            return type.cast(this);
        }
        throw new SQLException("Not a wrapper for " + type.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> type) {
        return type.isInstance(this);
    }
}
