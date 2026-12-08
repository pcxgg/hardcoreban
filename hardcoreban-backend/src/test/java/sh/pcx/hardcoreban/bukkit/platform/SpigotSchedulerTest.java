package sh.pcx.hardcoreban.bukkit.platform;

import org.bukkit.plugin.Plugin;
import sh.pcx.hardcoreban.bukkit.testkit.SchedulerContract;

class SpigotSchedulerTest extends SchedulerContract {

    @Override
    protected Scheduler create(Plugin plugin) {
        return new SpigotScheduler(plugin);
    }
}
