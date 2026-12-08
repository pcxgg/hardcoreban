package sh.pcx.hardcoreban.velocity;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.testkit.ConfigContract;

/** The test kit's {@link ConfigContract} for the proxy's bundled config.yml and {@link ProxySettings}. */
class ProxyConfigContractTest extends ConfigContract {

    @Override
    protected Map<?, ?> bundled() throws Exception {
        try (InputStream in = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("config.yml"))) {
            return new Yaml(new SafeConstructor(new LoaderOptions()))
                    .load(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** The shared storage settings read the SQLite file name too; the proxy never uses SQLite. */
    @Override
    protected Set<String> absentOnPurpose() {
        return Set.of("storage.sqlite.file");
    }

    @Override
    protected void read(ConfigReader reader) {
        ProxySettings.read(reader);
    }

    @Override
    protected int currentVersion() {
        return ProxySettings.CONFIG_VERSION;
    }
}
