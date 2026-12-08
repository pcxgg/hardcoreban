package sh.pcx.hardcoreban.bukkit;

import java.util.List;
import java.util.Set;
import sh.pcx.hardcoreban.bukkit.testkit.PluginContract;

/** The test kit's {@link PluginContract}: the standard flows of HardcoreBan. */
class PluginContractTest extends PluginContract {

    @Override
    protected List<String> playerCommands() {
        return List.of(
                "hcb",
                "hcb help",
                "hcb info",
                "hcb list",
                "hcb check KitPlayer",
                "hcb history KitPlayer",
                "hcb lives KitPlayer",
                "hcb lives KitPlayer add 1",
                "hcb stats",
                "hcb stats KitPlayer",
                "hcb top",
                "hcb gui",
                "hcb display actionbar off",
                "hcb reviveitem KitPlayer 1",
                "hcb ban KitTarget 1h test",
                "hcb check KitTarget",
                "hcb revive KitTarget",
                "hcb ban KitTarget 1h test",
                "hcb unban KitTarget",
                "hcb changelog",
                "hcb language download de",
                "hcb report");
    }

    @Override
    protected List<String> consoleCommands() {
        return List.of("hcb info", "hcb list", reloadCommand(), "hcb ban KitTarget 1h test", "hcb check KitTarget",
                "hcb history KitTarget", "hcb unban KitTarget");
    }

    /**
     * Reload reads config.yml and the messages file on the thread that ran the command: a few
     * kilobytes from the local disk, when an admin asks for it. The one file read allowed here;
     * reading them off the server thread would need the reply to wait for a second task.
     */
    @Override
    protected Set<String> allowedCalls() {
        return Set.of("bukkit.config.ConfigFiles.parse");
    }

    @Override
    protected String reloadCommand() {
        return "hcb reload";
    }
}
