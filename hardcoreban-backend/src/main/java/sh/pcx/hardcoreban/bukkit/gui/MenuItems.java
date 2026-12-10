package sh.pcx.hardcoreban.bukkit.gui;

import java.util.UUID;
import java.util.function.BiFunction;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import sh.pcx.hardcoreban.bukkit.platform.PlatformType;
import sh.pcx.hardcoreban.common.pcxapi.Versions;

/**
 * Keeps the game's own tooltip lines off menu buttons, so a button shows only its name and lore.
 *
 * <p>Since Minecraft 1.21.9 a player head whose profile is given by UUID alone gets a grey
 * "Dynamic" line from the client, and no Bukkit item flag hides it (HIDE_ADDITIONAL_TOOLTIP
 * covers a fixed list of older components). The {@code tooltip_display} component (1.21.5 and
 * newer) can hide any component's lines; Bukkit has no API for it on every supported version,
 * so it is set with {@code modifyItemStack}, which takes the same component text as
 * {@code /give}. Older servers have no such component and no such line; there the item flags
 * are used instead. The choice is made by the server's version, not by trying: on an unknown
 * component Paper, Folia and Spigot log an error with a stack trace and return the item
 * unchanged, they do not throw. Paper and Folia put the item's id in front of the text they are
 * given; Spigot parses the text as it is, so there it starts with the id itself
 * ({@code minecraft:arrow[...]}).
 *
 * <p>Heads of offline-mode players (version 3 UUIDs, which no Minecraft account has) get their
 * profile the same way, as a component, where the server supports it. Through
 * {@code SkullMeta.setOwnerProfile} Paper asks Mojang's session servers for the skin every time
 * such a head is drawn, which never finds one and fills the log with "Couldn't look up profile
 * properties" once the service answers HTTP 429. The client draws the id's default skin either way.
 */
final class MenuItems {

    /** Components whose tooltip lines a menu button never shows. */
    private static final String HIDDEN = "tooltip_display={hidden_components:[profile,attribute_modifiers]}";
    /** The first Minecraft version with the tooltip_display component. */
    static final String TOOLTIP_DISPLAY_SINCE = "1.21.5";
    /** Spigot's modifyItemStack wants the item id in front of the components. */
    private static final boolean ID_FIRST = PlatformType.detect() == PlatformType.SPIGOT;

    private MenuItems() {
    }

    /** {@code stack} without the game's own tooltip lines; the stack itself when that fails. */
    static ItemStack withoutDefaultTooltip(ItemStack stack) {
        return withoutDefaultTooltip(stack, null);
    }

    /**
     * {@code stack} without the game's own tooltip lines, and for a head whose profile should be
     * a component ({@link #profileAsComponent}), that profile.
     *
     * @param headProfile the id for the head's profile, or null when it has its profile already
     */
    static ItemStack withoutDefaultTooltip(ItemStack stack, UUID headProfile) {
        return withoutDefaultTooltip(stack, headProfile, minecraftVersion(), ID_FIRST, MenuItems::modify);
    }

    /** @param idFirst whether the text starts with the item's id (Spigot) */
    static ItemStack withoutDefaultTooltip(ItemStack stack, UUID headProfile, String minecraftVersion,
                                           boolean idFirst, BiFunction<ItemStack, String, ItemStack> modify) {
        if (hasTooltipDisplay(minecraftVersion)) {
            try {
                String components = components(headProfile);
                return modify.apply(stack, idFirst ? stack.getType().getKey() + components : components);
            } catch (RuntimeException | LinkageError e) {
                // A server or test double without the call: fall back to the item flags.
            }
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (headProfile != null && meta instanceof SkullMeta skull) {
                skull.setOwnerProfile(Bukkit.createPlayerProfile(headProfile));
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /**
     * Whether a head for {@code id} gets its profile as a component rather than through
     * {@code setOwnerProfile}: an offline-mode id on a server with the tooltip_display component.
     * Ids of real accounts keep {@code setOwnerProfile}, whose lookup finds their skin.
     */
    static boolean profileAsComponent(UUID id) {
        return profileAsComponent(id, minecraftVersion());
    }

    static boolean profileAsComponent(UUID id, String minecraftVersion) {
        return id != null && id.version() == 3 && hasTooltipDisplay(minecraftVersion);
    }

    static boolean hasTooltipDisplay(String minecraftVersion) {
        return minecraftVersion != null && !minecraftVersion.isBlank()
                && Versions.compare(minecraftVersion, TOOLTIP_DISPLAY_SINCE) >= 0;
    }

    /** The component text for {@code modifyItemStack}: the hidden lines, and the head's profile. */
    static String components(UUID headProfile) {
        if (headProfile == null) {
            return "[" + HIDDEN + "]";
        }
        long most = headProfile.getMostSignificantBits();
        long least = headProfile.getLeastSignificantBits();
        return "[profile={id:[I;" + (int) (most >> 32) + "," + (int) most + "," + (int) (least >> 32) + ","
                + (int) least + "]}," + HIDDEN + "]";
    }

    private static String minecraftVersion() {
        try {
            return Versions.minecraftOf(Bukkit.getBukkitVersion());
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static ItemStack modify(ItemStack stack, String components) {
        return Bukkit.getUnsafe().modifyItemStack(stack, components);
    }
}
