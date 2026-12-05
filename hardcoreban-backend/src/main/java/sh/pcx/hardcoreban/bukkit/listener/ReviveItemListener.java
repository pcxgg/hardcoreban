package sh.pcx.hardcoreban.bukkit.listener;

import java.util.Map;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;

/**
 * Using the revive item does nothing by itself (it is never placed or consumed this way); the
 * player is told to name who to revive with {@code /hardcoreban revive <player>}.
 */
public final class ReviveItemListener implements Listener {

    private final HardcoreBanPlugin plugin;

    public ReviveItemListener(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (!plugin.reviveItems().isReviveItem(event.getItem())) {
            return;
        }
        event.setCancelled(true);
        if (plugin.settings().revive().itemEnabled()) {
            plugin.text().send(event.getPlayer(), plugin.messages().get("revive-item-hint"), Map.of());
        }
    }
}
