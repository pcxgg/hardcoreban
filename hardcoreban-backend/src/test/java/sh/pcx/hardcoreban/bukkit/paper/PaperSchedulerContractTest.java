package sh.pcx.hardcoreban.bukkit.paper;

import org.bukkit.plugin.Plugin;
import sh.pcx.hardcoreban.bukkit.platform.Scheduler;
import sh.pcx.hardcoreban.bukkit.platform.SchedulerContractTest;

/** The shared scheduler rules against the Paper/Folia implementation. */
class PaperSchedulerContractTest extends SchedulerContractTest {

    @Override
    protected Scheduler create(Plugin plugin) {
        return new PaperScheduler(plugin);
    }
}
