package test.hcbe2e;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * E2E-only helper, never shipped: the test server has no permissions plugin, so the specs
 * grant permissions through this console command.
 *
 * <pre>
 *   /hcbe2e perm &lt;player&gt; &lt;permission&gt; &lt;true|false&gt;
 *   /hcbe2e where &lt;player&gt;   prints "e2e-where &lt;player&gt; &lt;world&gt; &lt;gamemode&gt;"
 *   /hcbe2e inv &lt;player&gt;     prints "e2e-inv &lt;player&gt; &lt;stacks in the inventory&gt; &lt;item on the cursor&gt;
 *                          dropped=&lt;item entities within 8 blocks&gt;"; on Folia "e2e-inv-pending &lt;token&gt;"
 *   /hcbe2e invresult &lt;token&gt;   that line once the player's thread has taken it (Folia)
 *   /hcbe2e config &lt;path&gt; &lt;value&gt;   sets a value in HardcoreBan's config.yml (true, false, a
 *                                   number or text); run /hcb reload afterwards
 *   /hcbe2e prop &lt;name&gt;     prints "e2e-prop &lt;name&gt;=&lt;value&gt;", a system property of the server JVM
 * </pre>
 */
public final class E2EHelperPlugin extends JavaPlugin {

    private static final boolean FOLIA = classExists("io.papermc.paper.threadedregions.RegionizedServer");

    private final Map<UUID, PermissionAttachment> attachments = new HashMap<>();
    /** Folia inventory snapshots by request token, see inv. */
    private final Map<String, String> snapshots = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger nextToken = new java.util.concurrent.atomic.AtomicInteger();

    private static boolean classExists(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** The e2e-inv line for {@code player}. On the player's own thread. */
    private static String inventory(Player player) {
        int stacks = 0;
        for (org.bukkit.inventory.ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() != org.bukkit.Material.AIR) {
                stacks++;
            }
        }
        org.bukkit.inventory.ItemStack cursor = player.getItemOnCursor();
        long dropped = player.getNearbyEntities(8, 8, 8).stream()
                .filter(entity -> entity instanceof org.bukkit.entity.Item).count();
        return "e2e-inv " + player.getName() + " " + stacks + " "
                + (cursor == null ? "air" : cursor.getType().name().toLowerCase(java.util.Locale.ROOT))
                + " dropped=" + dropped;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 4 && args[0].equals("perm")) {
            Player player = Bukkit.getPlayerExact(args[1]);
            if (player == null) {
                sender.sendMessage("e2e-error no player " + args[1]);
                return true;
            }
            PermissionAttachment attachment = attachments.computeIfAbsent(player.getUniqueId(),
                    id -> player.addAttachment(this));
            attachment.setPermission(args[2], Boolean.parseBoolean(args[3]));
            player.recalculatePermissions();
            sender.sendMessage("e2e-perm " + player.getName() + " " + args[2] + "="
                    + player.hasPermission(args[2]));
            return true;
        }
        if (args.length == 2 && args[0].equals("where")) {
            Player player = Bukkit.getPlayerExact(args[1]);
            if (player == null) {
                sender.sendMessage("e2e-error no player " + args[1]);
                return true;
            }
            sender.sendMessage("e2e-where " + player.getName() + " " + player.getWorld().getName() + " "
                    + player.getGameMode().name().toLowerCase(java.util.Locale.ROOT));
            return true;
        }
        if (args.length == 2 && args[0].equals("inv")) {
            Player player = Bukkit.getPlayerExact(args[1]);
            if (player == null) {
                sender.sendMessage("e2e-error no player " + args[1]);
                return true;
            }
            if (!FOLIA) {
                sender.sendMessage(inventory(player));
                return true;
            }
            // Folia runs console commands on the global thread, which may not touch the player:
            // the snapshot is taken on the player's own thread and fetched with invresult.
            String token = Integer.toString(nextToken.incrementAndGet());
            try {
                Object scheduler = org.bukkit.entity.Entity.class.getMethod("getScheduler").invoke(player);
                Class.forName("io.papermc.paper.threadedregions.scheduler.EntityScheduler")
                        .getMethod("run", org.bukkit.plugin.Plugin.class, java.util.function.Consumer.class,
                                Runnable.class)
                        .invoke(scheduler, this,
                                (java.util.function.Consumer<Object>) task -> snapshots.put(token, inventory(player)),
                                null);
            } catch (ReflectiveOperationException e) {
                sender.sendMessage("e2e-error " + e);
                return true;
            }
            sender.sendMessage("e2e-inv-pending " + token);
            return true;
        }
        if (args.length == 2 && args[0].equals("invresult")) {
            String line = snapshots.remove(args[1]);
            sender.sendMessage(line == null ? "e2e-inv-pending " + args[1] : line);
            return true;
        }
        if (args.length == 2 && args[0].equals("prop")) {
            sender.sendMessage("e2e-prop " + args[1] + "=" + System.getProperty(args[1], ""));
            return true;
        }
        if (args.length == 3 && args[0].equals("config")) {
            java.io.File file = new java.io.File(getDataFolder().getParentFile(), "HardcoreBan/config.yml");
            org.bukkit.configuration.file.YamlConfiguration yaml =
                    org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
            String raw = args[2];
            Object value = raw.equals("true") || raw.equals("false") ? (Object) Boolean.parseBoolean(raw)
                    : raw.matches("-?\\d+") ? (Object) Long.parseLong(raw) : raw;
            yaml.set(args[1], value);
            try {
                yaml.save(file);
            } catch (java.io.IOException e) {
                sender.sendMessage("e2e-error " + e.getMessage());
                return true;
            }
            sender.sendMessage("e2e-config " + args[1] + "=" + value);
            return true;
        }
        sender.sendMessage("e2e-error usage: /hcbe2e perm <player> <permission> <true|false> | where <player>"
                + " | inv <player> | invresult <token> | config <path> <value>");
        return true;
    }
}
