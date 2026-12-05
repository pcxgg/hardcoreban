package sh.pcx.hardcoreban.bukkit.paper;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import sh.pcx.hardcoreban.bukkit.platform.Scheduler;
import sh.pcx.hardcoreban.bukkit.platform.TaskHandle;

/**
 * {@link Scheduler} on Paper's region-aware schedulers. They exist on every Paper since 1.20
 * and are required on Folia, so Paper and Folia share this one implementation.
 */
final class PaperScheduler implements Scheduler {

    private final Plugin plugin;

    PaperScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public TaskHandle runGlobal(Runnable task) {
        return runGlobalLater(task, 1);
    }

    @Override
    public TaskHandle runGlobalLater(Runnable task, long delayTicks) {
        if (!plugin.isEnabled()) {
            return TaskHandle.NONE;
        }
        try {
            return wrap(Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> task.run(), Math.max(1, delayTicks)));
        } catch (IllegalPluginAccessException e) {
            return TaskHandle.NONE;
        }
    }

    @Override
    public TaskHandle runGlobalTimer(Runnable task, long delayTicks, long periodTicks) {
        if (!plugin.isEnabled()) {
            return TaskHandle.NONE;
        }
        try {
            return wrap(Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> task.run(),
                    Math.max(1, delayTicks), Math.max(1, periodTicks)));
        } catch (IllegalPluginAccessException e) {
            return TaskHandle.NONE;
        }
    }

    @Override
    public TaskHandle runAsync(Runnable task) {
        if (!plugin.isEnabled()) {
            return TaskHandle.NONE;
        }
        try {
            return wrap(Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run()));
        } catch (IllegalPluginAccessException e) {
            return TaskHandle.NONE;
        }
    }

    @Override
    public TaskHandle runAtLocation(Location location, Runnable task) {
        if (!plugin.isEnabled()) {
            return TaskHandle.NONE;
        }
        try {
            return wrap(Bukkit.getRegionScheduler().runDelayed(plugin, location, t -> task.run(), 1));
        } catch (IllegalPluginAccessException e) {
            return TaskHandle.NONE;
        }
    }

    @Override
    public TaskHandle runForEntity(Entity entity, Runnable task, Runnable retired) {
        return runForEntityLater(entity, task, retired, 1);
    }

    @Override
    public TaskHandle runForEntityLater(Entity entity, Runnable task, Runnable retired, long delayTicks) {
        ScheduledTask scheduled = null;
        if (plugin.isEnabled()) {
            try {
                // A player who left counts as retired even where the entity is not removed yet,
                // the same rule as on Spigot.
                scheduled = entity.getScheduler().runDelayed(plugin, t -> {
                    if (entity instanceof Player player && !player.isOnline()) {
                        if (retired != null) {
                            retired.run();
                        }
                    } else {
                        task.run();
                    }
                }, retired, Math.max(1, delayTicks));
            } catch (IllegalPluginAccessException e) {
                scheduled = null;
            }
        }
        if (scheduled == null) {
            // The entity is already removed (or the plugin is disabled): Paper does not call
            // the retired callback in that case.
            if (retired != null) {
                retired.run();
            }
            return TaskHandle.NONE;
        }
        return wrap(scheduled);
    }

    @Override
    public void cancelAll() {
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
        Bukkit.getAsyncScheduler().cancelTasks(plugin);
    }

    private static TaskHandle wrap(ScheduledTask task) {
        return new TaskHandle() {
            @Override
            public void cancel() {
                task.cancel();
            }

            @Override
            public boolean isCancelled() {
                return task.isCancelled();
            }
        };
    }
}
