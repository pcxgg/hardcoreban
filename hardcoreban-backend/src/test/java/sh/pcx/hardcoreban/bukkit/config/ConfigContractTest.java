package sh.pcx.hardcoreban.bukkit.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import sh.pcx.hardcoreban.bukkit.testkit.BukkitYaml;
import sh.pcx.hardcoreban.common.config.ConfigReader;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.testkit.ConfigContract;

/** The test kit's {@link ConfigContract} for the bundled config.yml and {@link PaperSettings}. */
class ConfigContractTest extends ConfigContract {

    @Override
    protected Map<?, ?> bundled() throws Exception {
        return BukkitYaml.toMap(BukkitYaml.resource(ConfigFiles.CONFIG));
    }

    /** spectator-mode.location is read only with restore-at: location. */
    @Override
    protected List<Map<?, ?>> variants(Map<?, ?> bundled) {
        return List.of(bundled, with(bundled, "spectator-mode.restore-at", "location"));
    }

    /**
     * lives.after-ban is optional on purpose: left out, a player gets the starting lives back
     * with the ban that took their last life. The bundled file shows it as a comment.
     */
    @Override
    protected Set<String> absentOnPurpose() {
        return Set.of("lives.after-ban");
    }

    @Override
    protected void read(ConfigReader reader) {
        PaperSettings.read(reader);
    }

    @Override
    protected int currentVersion() {
        return PaperSettings.CONFIG_VERSION;
    }
}
