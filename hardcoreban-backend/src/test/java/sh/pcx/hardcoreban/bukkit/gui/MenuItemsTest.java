package sh.pcx.hardcoreban.bukkit.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

/** Which way a menu item hides the game's own tooltip lines, by server version. */
class MenuItemsTest {

    private static final UUID OFFLINE = UUID.nameUUIDFromBytes("OfflinePlayer:Steve".getBytes(StandardCharsets.UTF_8));
    private static final UUID ACCOUNT = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    private final List<String> parsed = new ArrayList<>();

    @BeforeEach
    void server() {
        MockBukkit.mock();
    }

    @AfterEach
    void unmock() {
        MockBukkit.unmock();
    }

    private ItemStack modify(ItemStack stack, String components) {
        parsed.add(components);
        return new ItemStack(Material.DIAMOND);
    }

    @Test
    void beforeTooltipDisplayExistsTheItemFlagsAreUsedAndNothingIsParsed() {
        // Paper, Folia and Spigot 1.21.4 log an error for every unknown component instead of throwing.
        ItemStack stack = MenuItems.withoutDefaultTooltip(new ItemStack(Material.ARROW), null, "1.21.4", false, this::modify);

        assertEquals(List.of(), parsed);
        assertEquals(Material.ARROW, stack.getType());
        assertTrue(stack.getItemMeta().hasItemFlag(ItemFlag.HIDE_ATTRIBUTES));
        assertTrue(stack.getItemMeta().hasItemFlag(ItemFlag.HIDE_ADDITIONAL_TOOLTIP));
    }

    @Test
    void fromMinecraft1215TheTooltipDisplayComponentHidesTheLines() {
        for (String version : List.of("1.21.5", "1.21.11", "26.3")) {
            parsed.clear();
            ItemStack stack = MenuItems.withoutDefaultTooltip(new ItemStack(Material.ARROW), null, version, false, this::modify);

            assertEquals(List.of("[tooltip_display={hidden_components:[profile,attribute_modifiers]}]"), parsed, version);
            assertEquals(Material.DIAMOND, stack.getType(), "the modified stack is the one used");
        }
    }

    @Test
    void onSpigotTheTextStartsWithTheItemId() {
        // Spigot parses the text as a whole item; Paper and Folia put the id in front themselves.
        MenuItems.withoutDefaultTooltip(new ItemStack(Material.ARROW), null, "26.3", true, this::modify);

        assertEquals(List.of("minecraft:arrow[tooltip_display={hidden_components:[profile,attribute_modifiers]}]"),
                parsed);
    }

    @Test
    void anOfflineHeadGetsItsProfileAsAComponent() {
        assertTrue(MenuItems.profileAsComponent(OFFLINE, "26.3"));
        assertTrue(MenuItems.profileAsComponent(OFFLINE, "1.21.5"));
        assertFalse(MenuItems.profileAsComponent(OFFLINE, "1.21.4"), "no component path there");
        assertFalse(MenuItems.profileAsComponent(ACCOUNT, "26.3"), "a real account's skin is looked up");
        assertFalse(MenuItems.profileAsComponent(null, "26.3"));

        MenuItems.withoutDefaultTooltip(new ItemStack(Material.PLAYER_HEAD), OFFLINE, "26.3", false, this::modify);
        long most = OFFLINE.getMostSignificantBits();
        long least = OFFLINE.getLeastSignificantBits();
        assertEquals(List.of("[profile={id:[I;" + (int) (most >> 32) + "," + (int) most + "," + (int) (least >> 32)
                + "," + (int) least + "]},tooltip_display={hidden_components:[profile,attribute_modifiers]}]"), parsed);
    }

    @Test
    void theProfileComponentHoldsTheIdAsFourInts() {
        assertEquals("[profile={id:[I;1,2,3,4]},tooltip_display={hidden_components:[profile,attribute_modifiers]}]",
                MenuItems.components(UUID.fromString("00000001-0000-0002-0000-000300000004")));
        assertEquals("[profile={id:[I;-1,-2,-1,-1]},tooltip_display={hidden_components:[profile,attribute_modifiers]}]",
                MenuItems.components(UUID.fromString("ffffffff-ffff-fffe-ffff-ffffffffffff")));
    }

    @Test
    void whenTheComponentCannotBeSetTheHeadStillGetsItsProfile() {
        ItemStack stack = MenuItems.withoutDefaultTooltip(new ItemStack(Material.PLAYER_HEAD), OFFLINE, "26.3", false,
                (item, components) -> {
                    throw new UnsupportedOperationException("no modifyItemStack here");
                });

        SkullMeta meta = (SkullMeta) stack.getItemMeta();
        assertSame(Material.PLAYER_HEAD, stack.getType());
        assertEquals(OFFLINE, meta.getPlayerProfile().getId());
        assertTrue(meta.hasItemFlag(ItemFlag.HIDE_ADDITIONAL_TOOLTIP));
    }
}
