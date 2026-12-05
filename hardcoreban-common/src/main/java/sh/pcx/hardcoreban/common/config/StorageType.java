package sh.pcx.hardcoreban.common.config;

/** Where bans are stored. */
public enum StorageType {
    /** A local file; zero setup, single server. */
    SQLITE,
    /** A shared MySQL or MariaDB database; required for Velocity enforcement. */
    MYSQL,
    /** Proxy only: no database configured, the proxy plugin stays idle. */
    NONE
}
