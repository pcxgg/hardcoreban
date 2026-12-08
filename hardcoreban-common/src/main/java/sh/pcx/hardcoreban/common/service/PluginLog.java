package sh.pcx.hardcoreban.common.service;

/** Logging facade so the common code works with both java.util.logging and SLF4J. */
public interface PluginLog {

    /** A log that drops everything; for tests and code that runs before logging is set up. */
    PluginLog NONE = new PluginLog() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
        }

        @Override
        public void error(String message, Throwable error) {
        }

        @Override
        public void debug(String message) {
        }
    };

    void info(String message);

    void warn(String message);

    void error(String message, Throwable error);

    /** Only shown when {@code debug: true}. */
    void debug(String message);
}
