package sh.pcx.hardcoreban.common.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The {@code revive} section: the player-usable revive item. {@code /hardcoreban revive} for
 * staff works whatever is set here.
 *
 * @param itemEnabled     players may revive others with the item (off by default)
 * @param material        Bukkit material name of the item, upper case
 * @param name            MiniMessage display name
 * @param customModelData custom model data for resource packs, 0 = none
 * @param itemModel       item model key (Minecraft 1.21.4 and later), empty = none
 * @param xpCost          experience levels a revive with the item costs, 0 = free
 * @param recipeEnabled   the item can be crafted
 * @param shape           crafting grid rows (1 to 3 rows of 1 to 3 characters)
 * @param ingredients     grid character to material name, upper case
 */
public record ReviveSettings(boolean itemEnabled, String material, String name, int customModelData,
                             String itemModel, int xpCost, boolean recipeEnabled, List<String> shape,
                             Map<Character, String> ingredients) {

    public static final String DEFAULT_MATERIAL = "NETHER_STAR";
    public static final List<String> DEFAULT_SHAPE = List.of("GDG", "DTD", "GDG");
    public static final Map<Character, String> DEFAULT_INGREDIENTS =
            Map.of('G', "GOLD_BLOCK", 'D', "DIAMOND", 'T', "TOTEM_OF_UNDYING");

    static ReviveSettings read(ConfigReader reader) {
        boolean enabled = reader.bool("revive.item.enabled", false);
        String material = reader.string("revive.item.material", DEFAULT_MATERIAL).trim().toUpperCase(Locale.ROOT);
        if (material.isEmpty()) {
            reader.problem("revive.item.material: empty, using " + DEFAULT_MATERIAL);
            material = DEFAULT_MATERIAL;
        }
        String name = reader.string("revive.item.name", "<gold>Revive Token");
        int model = reader.integer("revive.item.custom-model-data", 0, 0, Integer.MAX_VALUE);
        String itemModel = reader.string("revive.item.item-model", "").trim().toLowerCase(Locale.ROOT);
        int xp = reader.integer("revive.item.xp-cost", 0, 0, 100_000);

        boolean recipe = reader.bool("revive.item.recipe.enabled", false);
        List<String> shape = reader.stringList("revive.item.recipe.shape", DEFAULT_SHAPE);
        Map<Character, String> ingredients = new LinkedHashMap<>();
        if (reader.has("revive.item.recipe.ingredients")) {
            for (Map.Entry<String, String> entry : reader.stringMap("revive.item.recipe.ingredients").entrySet()) {
                if (entry.getKey().length() != 1 || entry.getKey().isBlank()) {
                    reader.problem("revive.item.recipe.ingredients." + entry.getKey()
                            + ": a key must be one character, ignoring it");
                    continue;
                }
                ingredients.put(entry.getKey().charAt(0), entry.getValue().trim().toUpperCase(Locale.ROOT));
            }
        } else {
            ingredients.putAll(DEFAULT_INGREDIENTS);
        }
        String shapeProblem = shapeProblem(shape, ingredients);
        if (shapeProblem != null) {
            if (recipe) {
                reader.problem("revive.item.recipe: " + shapeProblem + ", the revive item cannot be crafted");
            }
            recipe = false;
        }
        return new ReviveSettings(enabled, material, name, model, itemModel, xp, recipe && enabled,
                List.copyOf(shape), Map.copyOf(ingredients));
    }

    /** Why the shape cannot be a crafting recipe, null when it can. */
    static String shapeProblem(List<String> shape, Map<Character, String> ingredients) {
        if (shape.isEmpty() || shape.size() > 3) {
            return "shape must have 1 to 3 rows";
        }
        int width = shape.get(0).length();
        boolean anyIngredient = false;
        for (String row : shape) {
            if (row.isEmpty() || row.length() > 3 || row.length() != width) {
                return "shape rows must all be 1 to 3 characters long and of equal length";
            }
            for (char c : row.toCharArray()) {
                if (c == ' ') {
                    continue;
                }
                if (!ingredients.containsKey(c)) {
                    return "'" + c + "' in the shape has no ingredient";
                }
                anyIngredient = true;
            }
        }
        return anyIngredient ? null : "shape has no ingredients";
    }
}
