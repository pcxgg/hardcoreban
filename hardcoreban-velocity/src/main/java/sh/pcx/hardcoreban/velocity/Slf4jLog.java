package sh.pcx.hardcoreban.velocity;

import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import sh.pcx.hardcoreban.common.service.PluginLog;

/** {@link PluginLog} over Velocity's SLF4J logger; debug lines are logged at INFO when enabled. */
final class Slf4jLog implements PluginLog {

    private final Logger logger;
    private final BooleanSupplier debug;

    Slf4jLog(Logger logger, BooleanSupplier debug) {
        this.logger = logger;
        this.debug = debug;
    }

    @Override
    public void info(String message) {
        logger.info(message);
    }

    @Override
    public void warn(String message) {
        logger.warn(message);
    }

    @Override
    public void error(String message, Throwable error) {
        logger.error(message, error);
    }

    @Override
    public void debug(String message) {
        if (debug.getAsBoolean()) {
            logger.info("[debug] " + message);
        }
    }
}
