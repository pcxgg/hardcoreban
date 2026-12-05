package sh.pcx.hardcoreban.bukkit.placeholder;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;

/**
 * {@code %hardcoreban_...%} for PlaceholderAPI; see {@link Placeholders} for the names. Only
 * loaded when PlaceholderAPI is installed. Registered by the plugin itself and kept across
 * PlaceholderAPI reloads.
 */
public final class HardcoreBanExpansion extends PlaceholderExpansion {

    private final HardcoreBanPlugin plugin;
    private final Placeholders placeholders;

    public HardcoreBanExpansion(HardcoreBanPlugin plugin, Placeholders placeholders) {
        this.plugin = plugin;
        this.placeholders = placeholders;
    }

    /**
     * Registers the expansion. Only call when PlaceholderAPI is enabled: this is the first
     * reference that loads PlaceholderAPI's classes.
     *
     * @return unregisters it again, null if PlaceholderAPI refused it
     */
    public static Runnable register(HardcoreBanPlugin plugin, Placeholders placeholders) {
        HardcoreBanExpansion expansion = new HardcoreBanExpansion(plugin, placeholders);
        return expansion.register() ? expansion::unregister : null;
    }

    @Override
    public String getIdentifier() {
        return "hardcoreban";
    }

    @Override
    public String getAuthor() {
        return String.join(", ", plugin.getDescription().getAuthors());
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (player == null) {
            return placeholders.resolve(null, null, null, params);
        }
        return placeholders.resolve(player.getUniqueId(), player.getName(), player.getPlayer(), params);
    }
}
