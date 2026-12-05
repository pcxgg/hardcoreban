package sh.pcx.hardcoreban.common.service;

/** Logging facade so the common code works with both java.util.logging and SLF4J. */
public interface PluginLog {

    void info(String message);

    void warn(String message);

    void error(String message, Throwable error);

    /** Only shown when {@code debug: true}. */
    void debug(String message);
}
