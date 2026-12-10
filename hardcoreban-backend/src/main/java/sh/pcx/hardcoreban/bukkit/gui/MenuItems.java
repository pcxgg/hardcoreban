package sh.pcx.hardcoreban.bukkit.gui;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Keeps the game's own tooltip lines off menu buttons, so a button shows only its name and lore.
 *
 * <p>Since Minecraft 1.21.9 a player head whose profile is given by UUID alone gets a grey
 * "Dynamic" line from the client, and no Bukkit item flag hides it (HIDE_ADDITIONAL_TOOLTIP
 * covers a fixed list of older components). The {@code tooltip_display} component (1.21.5 and
 * newer) can hide any component's lines; Bukkit has no API for it on every supported version,
 * so it is set with {@code modifyItemStack}, which takes the same component text as
 * {@code /give}. Older servers have no such component and no such line; there the item flags
 * are used instead.
 */
final class MenuItems {

    /** Components whose tooltip lines a menu button never shows. */
    private static final String HIDDEN = "[tooltip_display={hidden_components:[profile,attribute_modifiers]}]";

    private MenuItems() {
    }

    /** {@code stack} without the game's own tooltip lines; the stack itself when that fails. */
    static ItemStack withoutDefaultTooltip(ItemStack stack) {
        try {
            return Bukkit.getUnsafe().modifyItemStack(stack, HIDDEN);
        } catch (RuntimeException | LinkageError e) {
            // Before 1.21.5 (no tooltip_display), or a server or test double without the call.
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
                stack.setItemMeta(meta);
            }
            return stack;
        }
    }
}
