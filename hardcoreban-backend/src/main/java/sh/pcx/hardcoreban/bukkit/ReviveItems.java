package sh.pcx.hardcoreban.bukkit;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import sh.pcx.hardcoreban.common.config.ReviveSettings;

/**
 * The revive item: creating it, recognising it (by a persistent data marker, so a renamed copy
 * of the same material is not one), and its optional crafting recipe.
 */
public final class ReviveItems {

    private final HardcoreBanPlugin plugin;
    private final NamespacedKey marker;
    private final NamespacedKey recipeKey;
    private boolean recipeRegistered;

    ReviveItems(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
        this.marker = new NamespacedKey(plugin, "revive_item");
        this.recipeKey = new NamespacedKey(plugin, "revive_item");
    }

    /** A stack of revive items as currently configured. */
    public ItemStack create(int amount) {
        ReviveSettings settings = plugin.settings().revive();
        ItemStack item = new ItemStack(material(settings), Math.max(1, amount));
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        List<String> lore = new ArrayList<>();
        for (String line : plugin.messages().get("revive-item-lore").split("<newline>|<br>|\n")) {
            if (!line.isBlank()) {
                lore.add(line);
            }
        }
        plugin.text().decorate(meta, settings.name(), lore, Map.of());
        if (settings.customModelData() > 0) {
            try {
                meta.setCustomModelData(settings.customModelData());
            } catch (RuntimeException | LinkageError e) {
                plugin.log().debug("custom-model-data is not supported by this server: " + e);
            }
        }
        if (!settings.itemModel().isEmpty()) {
            setItemModel(meta, settings.itemModel());
        }
        meta.getPersistentDataContainer().set(marker, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    /** Whether {@code item} is a revive item (any material, as long as this plugin made it). */
    public boolean isReviveItem(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(marker, PersistentDataType.BYTE);
    }

    /**
     * Adds or removes the crafting recipe to match the settings. Global thread (on enable and
     * after a reload).
     */
    public void updateRecipe() {
        removeRecipe();
        ReviveSettings settings = plugin.settings().revive();
        if (!settings.recipeEnabled()) {
            return;
        }
        ShapedRecipe recipe = new ShapedRecipe(recipeKey, create(1));
        recipe.shape(settings.shape().toArray(String[]::new));
        for (Map.Entry<Character, String> ingredient : settings.ingredients().entrySet()) {
            if (settings.shape().stream().noneMatch(row -> row.indexOf(ingredient.getKey()) >= 0)) {
                continue;
            }
            Material material = Material.matchMaterial(ingredient.getValue());
            if (material == null || !material.isItem() || material == Material.AIR) {
                plugin.log().warn("revive.item.recipe.ingredients." + ingredient.getKey() + ": '"
                        + ingredient.getValue() + "' is not an item; the revive item cannot be crafted");
                return;
            }
            recipe.setIngredient(ingredient.getKey(), material);
        }
        try {
            recipeRegistered = Bukkit.addRecipe(recipe);
        } catch (RuntimeException e) {
            plugin.log().warn("Could not add the revive item recipe: " + e.getMessage());
        }
    }

    /** Removes the crafting recipe if this plugin added it. Global thread. */
    public void removeRecipe() {
        if (recipeRegistered) {
            recipeRegistered = false;
            try {
                Bukkit.removeRecipe(recipeKey);
            } catch (RuntimeException e) {
                plugin.log().debug("Could not remove the revive item recipe: " + e);
            }
        }
    }

    public NamespacedKey recipeKey() {
        return recipeKey;
    }

    private Material material(ReviveSettings settings) {
        Material material = Material.matchMaterial(settings.material());
        if (material == null || !material.isItem() || material == Material.AIR) {
            plugin.log().warn("revive.item.material: '" + settings.material() + "' is not an item, using "
                    + ReviveSettings.DEFAULT_MATERIAL);
            return Material.NETHER_STAR;
        }
        return material;
    }

    /** ItemMeta#setItemModel exists from Minecraft 1.21.4; the plugin is compiled against 1.21.1. */
    private void setItemModel(ItemMeta meta, String key) {
        NamespacedKey model = NamespacedKey.fromString(key);
        if (model == null) {
            plugin.log().warn("revive.item.item-model: '" + key + "' is not a valid key such as minecraft:totem");
            return;
        }
        try {
            applyItemModel(meta, model);
        } catch (NoSuchMethodException e) {
            plugin.log().warn("revive.item.item-model needs Minecraft 1.21.4 or later; ignoring it");
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.log().warn("Could not set revive.item.item-model: " + e);
        }
    }

    /**
     * Calls ItemMeta#setItemModel reflectively. The method is looked up on the public ItemMeta
     * interface, not on the meta's runtime class: Spigot's CraftMetaItem is package-private, so a
     * Method taken from it cannot be invoked from here (IllegalAccessException).
     */
    static void applyItemModel(ItemMeta meta, NamespacedKey model) throws ReflectiveOperationException {
        Method method = ItemMeta.class.getMethod("setItemModel", NamespacedKey.class);
        method.invoke(meta, model);
    }
}
