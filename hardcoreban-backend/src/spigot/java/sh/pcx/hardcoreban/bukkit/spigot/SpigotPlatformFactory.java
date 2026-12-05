package sh.pcx.hardcoreban.bukkit.spigot;

import org.bukkit.plugin.Plugin;
import sh.pcx.hardcoreban.bukkit.platform.Platform;
import sh.pcx.hardcoreban.bukkit.platform.PlatformFactory;
import sh.pcx.hardcoreban.bukkit.platform.PlatformType;
import sh.pcx.hardcoreban.bukkit.platform.Scheduler;
import sh.pcx.hardcoreban.bukkit.platform.SpigotScheduler;
import sh.pcx.hardcoreban.bukkit.platform.Text;

/** Spigot. Loaded by name from {@link Platform#create}. */
public final class SpigotPlatformFactory implements PlatformFactory {

    @Override
    public Platform create(Plugin plugin, PlatformType type) {
        SpigotScheduler scheduler = new SpigotScheduler(plugin);
        SpigotText text = new SpigotText(plugin);
        return new Platform() {
            @Override
            public PlatformType type() {
                return type;
            }

            @Override
            public Scheduler scheduler() {
                return scheduler;
            }

            @Override
            public Text text() {
                return text;
            }
        };
    }
}
