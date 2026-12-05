package sh.pcx.hardcoreban.common.config;

/**
 * A config source with {@code fail-closed} forced on: for running on defaults when the real
 * config.yml could not be read, so its fail-closed setting is unknown.
 */
public final class FailClosedSource implements ConfigSource {

    private final ConfigSource delegate;

    public FailClosedSource(ConfigSource delegate) {
        this.delegate = delegate;
    }

    @Override
    public Object get(String path) {
        return "fail-closed".equals(path) ? Boolean.TRUE : delegate.get(path);
    }
}
