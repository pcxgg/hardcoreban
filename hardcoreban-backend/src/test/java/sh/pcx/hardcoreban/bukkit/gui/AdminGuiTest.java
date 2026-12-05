package sh.pcx.hardcoreban.bukkit.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import sh.pcx.hardcoreban.bukkit.PluginTestSupport;
import sh.pcx.hardcoreban.common.model.Ban;

/** /hardcoreban gui: paging, pardon, extend and shorten, and that nothing can be taken out. */
class AdminGuiTest extends PluginTestSupport {

    private static final long HOUR = 3_600_000L;
    private PlayerMock admin;

    @BeforeEach
    void admin() {
        admin = join("Admin");
        admin.setOp(true);
    }

    private InventoryHolder openMenu(String command) {
        admin.performCommand(command);
        server.getScheduler().performOneTick();
        return top().getHolder();
    }

    private Inventory top() {
        return admin.getOpenInventory().getTopInventory();
    }

    private InventoryClickEvent click(int slot) {
        InventoryClickEvent event = admin.simulateInventoryClick(admin.getOpenInventory(), ClickType.LEFT, slot);
        server.getScheduler().performOneTick();
        return event;
    }

    private Ban banned(String name, long millis) {
        PlayerMock player = join(name);
        player.disconnect();
        return adminBan(player, millis);
    }

    @Test
    void listsTheActiveBansAPageAtATime() {
        for (int i = 0; i < 50; i++) {
            banned("P" + i, (i + 1) * HOUR);
        }

        AdminGui.ListMenu first = assertInstanceOf(AdminGui.ListMenu.class, openMenu("hcb gui"));
        assertEquals(1, first.page);
        assertEquals(45, first.shown.size());
        assertEquals("P0", first.shown.get(0).name(), "soonest expiry first");
        assertEquals(Material.PLAYER_HEAD, top().getItem(0).getType());
        assertNull(top().getItem(AdminGui.SLOT_PREVIOUS));
        assertEquals(Material.ARROW, top().getItem(AdminGui.SLOT_NEXT).getType());

        click(AdminGui.SLOT_NEXT);
        AdminGui.ListMenu second = assertInstanceOf(AdminGui.ListMenu.class, top().getHolder());
        assertEquals(2, second.page);
        assertEquals(5, second.shown.size());
        assertNull(top().getItem(AdminGui.SLOT_NEXT));

        click(AdminGui.SLOT_PREVIOUS);
        assertEquals(1, ((AdminGui.ListMenu) top().getHolder()).page);
    }

    @Test
    void anEmptyListSaysSo() {
        assertInstanceOf(AdminGui.ListMenu.class, openMenu("hcb gui"));
        ItemStack empty = top().getItem(22);
        assertNotNull(empty);
        assertEquals(Material.LIME_STAINED_GLASS_PANE, empty.getType());
    }

    @Test
    void extendShortenAndPardon() {
        Ban ban = banned("Victim", 5 * HOUR);
        openMenu("hcb gui");

        click(0);
        AdminGui.BanMenu menu = assertInstanceOf(AdminGui.BanMenu.class, top().getHolder());
        assertEquals(ban.uuid(), menu.ban.uuid());

        click(AdminGui.SLOT_EXTEND_FIRST + 1);
        assertEquals(ban.expiresAt() + 24 * HOUR, plugin.service().activeBan(ban.uuid()).orElseThrow().expiresAt());
        assertTrue(lines(admin).stream().anyMatch(line -> line.startsWith("The ban of Victim now ends in 1d 5h")));
        assertInstanceOf(AdminGui.BanMenu.class, top().getHolder(), "redrawn with the new end");

        click(AdminGui.SLOT_SHORTEN_FIRST);
        assertEquals(ban.expiresAt() + 23 * HOUR, plugin.service().activeBan(ban.uuid()).orElseThrow().expiresAt());

        click(AdminGui.SLOT_PARDON);
        assertFalse(banned(ban.uuid()));
        assertTrue(lines(admin).contains("Lifted the hardcore ban of Victim."));
    }

    @Test
    void shorteningPastTheEndEndsTheBan() {
        Ban ban = banned("Victim", HOUR / 2);
        openMenu("hcb gui");
        click(0);
        click(AdminGui.SLOT_SHORTEN_FIRST);
        await("the ban to end", () -> !banned(ban.uuid()));
    }

    @Test
    void aBanThatChangedMeanwhileIsNotTouched() {
        Ban ban = banned("Victim", 5 * HOUR);
        openMenu("hcb gui");
        click(0);
        console("hcb unban Victim");
        lines(admin);

        click(AdminGui.SLOT_EXTEND_FIRST);

        assertFalse(banned(ban.uuid()));
        assertEquals(List.of("The ban of Victim has ended or changed in the meantime."), lines(admin));
        assertInstanceOf(AdminGui.ListMenu.class, top().getHolder());
    }

    @Test
    void buttonsNeedTheirOwnPermissions() {
        Ban ban = banned("Victim", 5 * HOUR);
        admin.setOp(false);
        admin.addAttachment(plugin, AdminGui.PERMISSION, true);
        openMenu("hcb gui");
        click(0);
        lines(admin);

        click(AdminGui.SLOT_PARDON);
        click(AdminGui.SLOT_EXTEND_FIRST);

        assertTrue(banned(ban.uuid()));
        assertEquals(ban.expiresAt(), plugin.service().activeBan(ban.uuid()).orElseThrow().expiresAt());
        assertEquals(List.of("You don't have permission to do that.", "You don't have permission to do that."),
                lines(admin));
    }

    @Test
    void nothingCanBeTakenOutOrPutIn() {
        banned("Victim", 5 * HOUR);
        admin.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        openMenu("hcb gui");
        InventoryView view = admin.getOpenInventory();

        for (ClickType type : new ClickType[] {ClickType.LEFT, ClickType.SHIFT_LEFT, ClickType.NUMBER_KEY,
                ClickType.DOUBLE_CLICK, ClickType.DROP, ClickType.MIDDLE}) {
            InventoryClickEvent event = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 0, type,
                    InventoryAction.PICKUP_ALL);
            server.getPluginManager().callEvent(event);
            assertTrue(event.isCancelled(), type + " in the menu");
        }
        // Shift-click from the player's own inventory into the menu.
        int bottomSlot = view.getTopInventory().getSize() + 27;
        InventoryClickEvent shift = new InventoryClickEvent(view, InventoryType.SlotType.QUICKBAR, bottomSlot,
                ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        server.getPluginManager().callEvent(shift);
        assertTrue(shift.isCancelled());

        InventoryDragEvent drag = new InventoryDragEvent(view, null, new ItemStack(Material.DIAMOND), false,
                Map.of(1, new ItemStack(Material.DIAMOND)));
        server.getPluginManager().callEvent(drag);
        assertTrue(drag.isCancelled());
    }

    @Test
    void consoleCannotOpenIt() {
        console("hcb gui");
        assertEquals(List.of("Only players can do that."), consoleLines());
    }

    @Test
    void playersWithoutThePermissionCannotOpenIt() {
        PlayerMock nobody = join("Nobody");
        nobody.performCommand("hcb gui");
        server.getScheduler().performOneTick();
        assertEquals(List.of("You don't have permission to do that."), lines(nobody));
        Inventory top = nobody.getOpenInventory().getTopInventory();
        assertFalse(top != null && top.getHolder() instanceof AdminGui.ListMenu);
    }

    @Test
    void theMenuCanBeSwitchedOffInTheConfig() throws java.io.IOException {
        restartWithConfig(config -> config.replace("admin-gui:\n  enabled: true", "admin-gui:\n  enabled: false"));
        banned("Alice", HOUR);
        lines(admin);

        admin.performCommand("hcb gui");
        server.getScheduler().performOneTick();

        assertFalse(top() != null && top().getHolder() instanceof AdminGui.ListMenu, "no menu opened");
        assertEquals(List.of("You don't have permission to do that."), lines(admin));
        assertFalse(server.getCommandTabComplete(admin, "hcb ").contains("gui"));
    }
}
