package sh.pcx.hardcoreban.bukkit;

import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import sh.pcx.hardcoreban.common.hooks.CommandTemplates;

/**
 * Runs the console commands of {@code command-hooks}. Commands always run on the global
 * thread (the main thread on Spigot and Paper, the global region on Folia), one after the
 * other, after the event that triggered them. A failing command is logged and the others still
 * run.
 */
final class CommandHooks {

    private final HardcoreBanPlugin plugin;

    CommandHooks(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Fills {@code templates} with {@code values} now and runs them on the global thread. Any
     * thread.
     *
     * @param hook the hook's name, for the log
     */
    void run(String hook, List<String> templates, Map<String, String> values) {
        if (templates.isEmpty()) {
            return;
        }
        List<String> commands = templates.stream()
                .map(template -> CommandTemplates.fill(template, values))
                .filter(java.util.Objects::nonNull)
                .toList();
        plugin.scheduler().runGlobal(() -> {
            for (String command : commands) {
                plugin.log().debug("Running the " + hook + " command: " + command);
                try {
                    if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)) {
                        plugin.log().warn("The " + hook + " command '" + command + "' is not a known command");
                    }
                } catch (RuntimeException e) {
                    plugin.log().warn("The " + hook + " command '" + command + "' failed: " + e);
                }
            }
        });
    }
}
