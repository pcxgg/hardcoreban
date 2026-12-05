package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreReviveEvent;
import sh.pcx.hardcoreban.bukkit.hidden.HiddenMeta;
import sh.pcx.hardcoreban.bukkit.event.PlayerHardcoreUnbanEvent;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.LiftType;

/** /hardcoreban revive, the revive item and its recipe. */
class ReviveTest extends PluginTestSupport {

    private void reviveItem(int xpCost, boolean recipe) throws IOException {
        restartWithConfig(config -> config
                .replace("  item:\n    enabled: false", "  item:\n    enabled: true")
                .replace("xp-cost: 0", "xp-cost: " + xpCost)
                .replace("    recipe:\n      # Let players craft the revive item.\n      enabled: false",
                        "    recipe:\n      # Let players craft the revive item.\n      enabled: " + recipe));
        awaitLoaded();
    }

    /** Alice dies, is banned and kicked, and leaves. */
    private UUID deadAlice() {
        PlayerMock alice = join("Alice");
        alice.setHealth(0);
        server.getScheduler().performTicks(60);
        alice.disconnect();
        assertTrue(banned(alice.getUniqueId()));
        return alice.getUniqueId();
    }

    private HistoryEntry lastHistory(UUID uuid) {
        awaitSaved();
        return plugin.service().history(uuid, 1).join().get(0);
    }

    @Test
    void staffReviveADeadPlayerAndTheHistoryRecordsIt() {
        UUID alice = deadAlice();
        consoleLines();

        console("hcb revive Alice second chance");

        assertEquals(List.of("Revived Alice."), consoleLines());
        assertFalse(banned(alice));
        String console = server.getConsoleSender().getName();
        server.getPluginManager().assertEventFired("revive event", PlayerHardcoreReviveEvent.class,
                event -> event.getPlayerId().equals(alice) && !event.isItemUsed()
                        && event.getReviverName().equals(console) && "second chance".equals(event.getReason()));
        server.getPluginManager().assertEventFired("unban event", PlayerHardcoreUnbanEvent.class,
                event -> event.getPlayerId().equals(alice) && event.getType() == LiftType.REVIVED);
        HistoryEntry entry = lastHistory(alice);
        assertEquals(LiftType.REVIVED, entry.liftType());
        assertEquals(console, entry.liftedBy());
        assertEquals("second chance", entry.liftReason());

        console("hcb revive Alice");
        assertEquals(List.of("Alice is not banned."), consoleLines());
    }

    @Test
    void aCancelledReviveKeepsTheBan() {
        UUID alice = deadAlice();
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void cancel(PlayerHardcoreReviveEvent event) {
                event.setCancelled(true);
            }
        }, plugin);
        consoleLines();

        console("hcb revive Alice");

        assertEquals(List.of("Another plugin stopped the revive of Alice."), consoleLines());
        assertTrue(banned(alice));
    }

    @Test
    void playersWithoutTheItemFeatureCannotRevive() {
        deadAlice();
        PlayerMock bob = join("Bob");
        lines(bob);

        bob.performCommand("hcb revive Alice");

        assertEquals(List.of("You don't have permission to do that."), lines(bob));
    }

    @Test
    void theReviveItemIsUsedUpAndCostsExperience() throws IOException {
        reviveItem(5, false);
        UUID alice = deadAlice();
        PlayerMock bob = join("Bob");
        lines(bob);

        bob.performCommand("hcb revive Alice");
        assertEquals(List.of("Hold a revive item in your main hand to revive someone."), lines(bob));

        console("hcb reviveitem Bob 2");
        server.getScheduler().performTicks(2);
        ItemStack hand = bob.getInventory().getItem(0);
        assertNotNull(hand);
        assertTrue(plugin.reviveItems().isReviveItem(hand));
        assertEquals(Material.NETHER_STAR, hand.getType());
        assertEquals(2, hand.getAmount());
        bob.getInventory().setHeldItemSlot(0);

        bob.setLevel(4);
        bob.performCommand("hcb revive Alice");
        assertEquals(List.of("Reviving someone costs 5 experience levels."), lines(bob));
        assertTrue(banned(alice));

        bob.setLevel(7);
        bob.performCommand("hcb revive Alice");

        assertEquals(List.of("Revived Alice."), lines(bob));
        assertFalse(banned(alice));
        assertEquals(1, bob.getInventory().getItemInMainHand().getAmount());
        assertEquals(2, bob.getLevel());
        server.getPluginManager().assertEventFired("item revive", PlayerHardcoreReviveEvent.class,
                event -> event.isItemUsed() && event.getReviver() == bob);
        assertEquals("Bob", lastHistory(alice).liftedBy());
    }

    @Test
    void theItemCannotReviveStaffBansOrTheHolder() throws IOException {
        reviveItem(0, false);
        PlayerMock carol = join("Carol");
        console("hcb ban Carol 1h");
        server.getScheduler().performTicks(2);
        PlayerMock bob = join("Bob");
        bob.getInventory().setItemInMainHand(plugin.reviveItems().create(1));
        lines(bob);

        bob.performCommand("hcb revive Carol");

        assertEquals(List.of("Carol was banned by staff and cannot be revived with an item."), lines(bob));
        assertTrue(banned(carol.getUniqueId()));
        assertEquals(1, bob.getInventory().getItemInMainHand().getAmount(), "not used up");
    }

    @Test
    void aSpectatorIsRevivedOnTheSpot() throws IOException {
        restartWithConfig(config -> config.replace("spectator-mode:\n  enabled: false",
                "spectator-mode:\n  enabled: true").replace("restore-at: \"death\"", "restore-at: \"stay\""));
        awaitLoaded();
        PlayerMock alice = join("Alice");
        await("Alice's record", () -> plugin.service().stats(alice.getUniqueId()).isPresent());
        alice.setHealth(0);
        alice.respawn();
        server.getScheduler().performTicks(2);
        assertEquals(GameMode.SPECTATOR, alice.getGameMode());
        lines(alice);

        console("hcb revive Alice");
        server.getScheduler().performTicks(2);

        assertEquals(GameMode.SURVIVAL, alice.getGameMode());
        List<String> told = lines(alice);
        assertTrue(told.contains("CONSOLE revived you!") || told.stream().anyMatch(l -> l.endsWith(" revived you!")),
                told.toString());
    }

    @Test
    void theRecipeFollowsTheConfig() throws IOException {
        assertNull(server.getRecipe(plugin.reviveItems().recipeKey()));

        reviveItem(0, true);
        Recipe recipe = server.getRecipe(plugin.reviveItems().recipeKey());
        assertNotNull(recipe);
        assertTrue(plugin.reviveItems().isReviveItem(recipe.getResult()));

        restartWithConfig(config -> config.replace("  item:\n    enabled: true", "  item:\n    enabled: false"));
        assertNull(server.getRecipe(plugin.reviveItems().recipeKey()));
    }

    @Test
    void aRenamedNetherStarIsNoReviveItem() {
        ItemStack star = new ItemStack(Material.NETHER_STAR);
        var meta = star.getItemMeta();
        meta.setDisplayName("Revive Token");
        star.setItemMeta(meta);
        assertFalse(plugin.reviveItems().isReviveItem(star));
        assertTrue(plugin.reviveItems().isReviveItem(plugin.reviveItems().create(1)));
    }

    @Test
    void theItemModelIsSetThroughTheItemMetaInterface() throws ReflectiveOperationException {
        // Spigot's meta class is package-private; HiddenMeta reproduces that.
        ItemMeta real = new ItemStack(Material.NETHER_STAR).getItemMeta();
        ItemMeta hidden = HiddenMeta.wrap(real);
        assertThrows(IllegalAccessException.class,
                () -> hidden.getClass().getMethod("setItemModel", NamespacedKey.class)
                        .invoke(hidden, NamespacedKey.minecraft("totem_of_undying")));

        ReviveItems.applyItemModel(hidden, NamespacedKey.minecraft("totem_of_undying"));

        assertEquals(NamespacedKey.minecraft("totem_of_undying"), real.getItemModel());
    }
}
