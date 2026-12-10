package sh.pcx.hardcoreban.bukkit.gui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import sh.pcx.hardcoreban.bukkit.Enforcement;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/**
 * {@code /hardcoreban gui}: a chest menu of the active bans, a page at a time, and per ban a
 * menu to pardon it, extend or shorten it, or show its history.
 *
 * <p>Extraction-proof: every click and drag while one of these menus is the top inventory is
 * cancelled, in either half of the view, so nothing can be taken out, shift-clicked in or
 * collected. The items are drawn fresh for each view and carry no value.
 *
 * <p>Folia-safe: menus are opened on the viewer's entity scheduler and clicks are handled in
 * the click event, which runs on the viewer's thread. Actions only touch the ban cache and
 * hand anything that concerns the banned player to {@link Enforcement}, which hops to their
 * thread.
 */
public final class AdminGui implements Listener {

    public static final String PERMISSION = "hardcoreban.gui";
    static final int PAGE_SIZE = 45;
    static final int SLOT_PREVIOUS = 45;
    static final int SLOT_CLOSE = 49;
    static final int SLOT_NEXT = 53;
    static final int SLOT_HEAD = 4;
    static final int SLOT_PARDON = 13;
    static final int SLOT_HISTORY = 22;
    static final int SLOT_BACK = 18;
    /** Shorten buttons count down from here (largest step leftmost), extend buttons up from 15. */
    static final int SLOT_SHORTEN_FIRST = 11;
    static final int SLOT_EXTEND_FIRST = 15;
    /** Characters of a ban reason per lore line. */
    static final int REASON_WIDTH = 36;
    private static final long MINUTE = 60_000L;

    /** The list of bans. {@code shown} holds the ban in each slot when the page was drawn. */
    static final class ListMenu implements InventoryHolder {
        final int page;
        final List<Ban> shown;
        Inventory inventory;

        ListMenu(int page, List<Ban> shown) {
            this.page = page;
            this.shown = shown;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** One ban's actions. {@code ban} is the ban as drawn; actions check it is still the active one. */
    static final class BanMenu implements InventoryHolder {
        final Ban ban;
        final int returnPage;
        Inventory inventory;

        BanMenu(Ban ban, int returnPage) {
            this.ban = ban;
            this.returnPage = returnPage;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final HardcoreBanPlugin plugin;

    public AdminGui(HardcoreBanPlugin plugin) {
        this.plugin = plugin;
    }

    /** Opens the list at {@code page} (1-based). Any thread; opens on the viewer's thread. */
    public void open(Player viewer, int page) {
        plugin.scheduler().runForEntity(viewer, () -> {
            if (viewer.isOnline()) {
                viewer.openInventory(listInventory(page));
            }
        }, null);
    }

    // ------------------------------------------------------------------ drawing

    Inventory listInventory(int requestedPage) {
        BanService service = plugin.service();
        List<Ban> bans = service.activeBans();
        int pages = Math.max(1, (bans.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(1, Math.min(requestedPage, pages));
        List<Ban> shown = bans.isEmpty() ? List.of()
                : List.copyOf(bans.subList((page - 1) * PAGE_SIZE, Math.min(bans.size(), page * PAGE_SIZE)));
        ListMenu menu = new ListMenu(page, shown);
        Inventory inventory = Bukkit.createInventory(menu, 54, title("gui-title",
                Messages.placeholders("count", String.valueOf(bans.size()), "page", String.valueOf(page),
                        "pages", String.valueOf(pages))));
        menu.inventory = inventory;
        for (int i = 0; i < shown.size(); i++) {
            inventory.setItem(i, banItem(shown.get(i), "gui-ban-lore"));
        }
        if (shown.isEmpty()) {
            inventory.setItem(22, item(Material.LIME_STAINED_GLASS_PANE, "gui-empty", Map.of()));
        }
        if (page > 1) {
            inventory.setItem(SLOT_PREVIOUS, item(Material.ARROW, "gui-previous", Map.of()));
        }
        if (page < pages) {
            inventory.setItem(SLOT_NEXT, item(Material.ARROW, "gui-next", Map.of()));
        }
        inventory.setItem(SLOT_CLOSE, item(Material.BARRIER, "gui-close", Map.of()));
        return inventory;
    }

    Inventory banInventory(Ban ban, int returnPage) {
        BanMenu menu = new BanMenu(ban, returnPage);
        Inventory inventory = Bukkit.createInventory(menu, 27, title("gui-ban-title",
                Messages.placeholders("player", titleName(ban.name()))));
        menu.inventory = inventory;
        inventory.setItem(SLOT_HEAD, banItem(ban, "gui-ban-details"));
        inventory.setItem(SLOT_PARDON, item(Material.MILK_BUCKET, "gui-pardon", Map.of()));
        List<Long> steps = plugin.settings().adminGui().stepsMs();
        long remaining = ban.remainingMillis(plugin.service().now());
        for (int i = 0; i < steps.size(); i++) {
            if (ban.isPermanent()) {
                // The same places stay taken, so a permanent ban says why it has no buttons.
                ItemStack fixed = item(Material.GRAY_STAINED_GLASS_PANE, "gui-permanent", Map.of());
                inventory.setItem(SLOT_SHORTEN_FIRST - i, fixed);
                inventory.setItem(SLOT_EXTEND_FIRST + i, fixed);
                continue;
            }
            String step = plugin.messages().duration(steps.get(i));
            long shortened = remaining - steps.get(i);
            inventory.setItem(SLOT_SHORTEN_FIRST - i, item(Material.LIME_STAINED_GLASS_PANE,
                    shortened > 0 ? "gui-shorten" : "gui-shorten-ends", Messages.placeholders("step", step,
                            "after", timeLeft(Math.max(0, shortened)))));
            inventory.setItem(SLOT_EXTEND_FIRST + i, item(Material.RED_STAINED_GLASS_PANE, "gui-extend",
                    Messages.placeholders("step", step, "after", timeLeft(remaining + steps.get(i)))));
        }
        inventory.setItem(SLOT_HISTORY, item(Material.BOOK, "gui-history", Map.of()));
        inventory.setItem(SLOT_BACK, item(Material.ARROW, "gui-back", Map.of()));
        return inventory;
    }

    private ItemStack banItem(Ban ban, String loreKey) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = head.getItemMeta();
        UUID componentProfile = null;
        if (meta instanceof SkullMeta skull && !plugin.bedrock().isBedrock(ban.uuid())) {
            if (MenuItems.profileAsComponent(ban.uuid())) {
                // An offline-mode id: set as a component below, so the server never looks it up.
                componentProfile = ban.uuid();
            } else {
                try {
                    // A profile by UUID only: no name validation and no lookup by name.
                    skull.setOwnerProfile(Bukkit.createPlayerProfile(ban.uuid()));
                } catch (RuntimeException e) {
                    plugin.log().debug("No head for " + ban.name() + ": " + e);
                }
            }
        }
        Map<String, String> placeholders = new java.util.LinkedHashMap<>(
                plugin.enforcement().banPlaceholders(ban));
        placeholders.put("player", ban.name());
        placeholders.put("time", timeLeft(ban.remainingMillis(plugin.service().now())));
        placeholders.put("duration", plugin.messages().duration(ban.durationMillis()));
        // A death or combat-log ban has no issuer and no reason of its own: its lore leaves out
        // those lines rather than repeating "death" as the issuer and showing an empty reason.
        decorate(meta, "gui-ban-name", Enforcement.automatic(ban) ? loreKey + "-auto" : loreKey, placeholders);
        head.setItemMeta(meta);
        return MenuItems.withoutDefaultTooltip(head, componentProfile);
    }

    /**
     * A time left as a menu shows it. A menu is drawn once and does not count down, so it shows
     * whole minutes, rounded up ("20h 59m 22s" reads "21h"), and seconds only under a minute.
     */
    String timeLeft(long millis) {
        if (millis != Ban.PERMANENT && millis > MINUTE) {
            millis = (millis + MINUTE - 1) / MINUTE * MINUTE;
        }
        return plugin.messages().duration(millis);
    }

    private ItemStack item(Material material, String key, Map<String, String> placeholders) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        decorate(meta, key, key + "-lore", placeholders);
        stack.setItemMeta(meta);
        return MenuItems.withoutDefaultTooltip(stack);
    }

    /**
     * Name from {@code nameKey}; lore lines from {@code loreKey}, split at {@code <newline>}. A
     * long {@code <reason>} goes on as many gui-reason-more lines as it needs, since the game
     * draws a lore line as one line however wide it is.
     */
    private void decorate(ItemMeta meta, String nameKey, String loreKey, Map<String, String> placeholders) {
        if (meta == null) {
            return;
        }
        List<String> lore = new ArrayList<>();
        Map<String, String> values = new LinkedHashMap<>(placeholders);
        if (plugin.messages().has(loreKey)) {
            for (String line : plugin.messages().get(loreKey).split("<newline>|<br>")) {
                lore.add(line);
                String reason = placeholders.get("reason");
                if (reason == null || !line.contains("<reason>")) {
                    continue;
                }
                // The first line also holds the label ("Reason: "), so it takes that much less.
                String label = line.substring(0, line.indexOf("<reason>")).replaceAll("<[^>]*>", "");
                List<String> parts = wrap(reason, Math.max(REASON_WIDTH / 2, REASON_WIDTH - label.length()),
                        REASON_WIDTH);
                values.put("reason", parts.get(0));
                for (int i = 1; i < parts.size(); i++) {
                    String tag = "reason-" + (i + 1);
                    values.put(tag, parts.get(i));
                    lore.add(plugin.messages().get("gui-reason-more").replace("<reason>", "<" + tag + ">"));
                }
            }
        }
        plugin.text().decorate(meta, plugin.messages().get(nameKey), lore, values);
    }

    /** {@code text} in lines of at most {@code width} characters, broken at spaces where it can be. */
    static List<String> wrap(String text, int width) {
        return wrap(text, width, width);
    }

    /** {@link #wrap(String, int)} with a first line of at most {@code firstWidth} characters. */
    static List<String> wrap(String text, int firstWidth, int width) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            while (word.length() > (lines.isEmpty() ? firstWidth : width)) {
                if (!line.isEmpty()) {
                    lines.add(line.toString());
                    line.setLength(0);
                    continue;
                }
                int cut = lines.isEmpty() ? firstWidth : width;
                lines.add(word.substring(0, cut));
                word = word.substring(cut);
            }
            if (!line.isEmpty() && line.length() + 1 + word.length() > (lines.isEmpty() ? firstWidth : width)) {
                lines.add(line.toString());
                line.setLength(0);
            }
            if (!line.isEmpty()) {
                line.append(' ');
            }
            line.append(word);
        }
        if (!line.isEmpty() || lines.isEmpty()) {
            lines.add(line.toString());
        }
        return lines;
    }

    /**
     * The name for a menu title. A ban made by UUID for a player this server has never seen has
     * the UUID as its name, which is wider than a menu title: its first block stands for it there.
     */
    static String titleName(String name) {
        try {
            UUID.fromString(name);
            return name.length() == 36 ? name.substring(0, 8) + "\u2026" : name;
        } catch (IllegalArgumentException e) {
            return name;
        }
    }

    private String title(String key, Map<String, String> placeholders) {
        return plugin.text().legacy(plugin.messages().get(key), placeholders);
    }

    // ------------------------------------------------------------------ clicks

    /** LOWEST so no other plugin sees an uncancelled click into these menus. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof ListMenu) && !(holder instanceof BanMenu)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player viewer)
                || event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) {
            return;
        }
        if (!viewer.hasPermission(PERMISSION)) {
            viewer.closeInventory();
            return;
        }
        if (holder instanceof ListMenu list) {
            clickList(viewer, list, event.getRawSlot());
        } else {
            clickBan(viewer, (BanMenu) holder, event.getRawSlot());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof ListMenu || holder instanceof BanMenu) {
            event.setCancelled(true);
        }
    }

    private void clickList(Player viewer, ListMenu menu, int slot) {
        if (slot == SLOT_CLOSE) {
            later(viewer, viewer::closeInventory);
        } else if (slot == SLOT_PREVIOUS && menu.page > 1) {
            later(viewer, () -> viewer.openInventory(listInventory(menu.page - 1)));
        } else if (slot == SLOT_NEXT) {
            later(viewer, () -> viewer.openInventory(listInventory(menu.page + 1)));
        } else if (slot < menu.shown.size()) {
            Optional<Ban> current = current(menu.shown.get(slot));
            if (current.isEmpty()) {
                send(viewer, "gui-ban-changed", menu.shown.get(slot).name());
                later(viewer, () -> viewer.openInventory(listInventory(menu.page)));
                return;
            }
            later(viewer, () -> viewer.openInventory(banInventory(current.get(), menu.page)));
        }
    }

    private void clickBan(Player viewer, BanMenu menu, int slot) {
        if (slot == SLOT_BACK) {
            later(viewer, () -> viewer.openInventory(listInventory(menu.returnPage)));
            return;
        }
        if (slot == SLOT_HISTORY) {
            later(viewer, () -> {
                viewer.closeInventory();
                Bukkit.dispatchCommand(viewer, "hardcoreban history " + menu.ban.uuid());
            });
            return;
        }
        boolean pardon = slot == SLOT_PARDON;
        long change = stepAt(slot);
        if (!pardon && change == 0) {
            return;
        }
        Optional<Ban> current = current(menu.ban);
        if (current.isEmpty()) {
            send(viewer, "gui-ban-changed", menu.ban.name());
            later(viewer, () -> viewer.openInventory(listInventory(menu.returnPage)));
            return;
        }
        Ban ban = current.get();
        if (pardon) {
            if (!viewer.hasPermission("hardcoreban.unban")) {
                send(viewer, "no-permission", ban.name());
                return;
            }
            later(viewer, () -> {
                viewer.closeInventory();
                Bukkit.dispatchCommand(viewer, "hardcoreban unban " + ban.uuid());
            });
            return;
        }
        if (!viewer.hasPermission("hardcoreban.ban")) {
            send(viewer, "no-permission", ban.name());
            return;
        }
        if (ban.isPermanent()) {
            return;
        }
        BanService service = plugin.service();
        long now = service.now();
        long expiresAt = Math.max(now, ban.expiresAt() + change);
        Optional<Ban> changed = service.setExpiry(ban.uuid(), expiresAt);
        if (changed.isEmpty()) {
            send(viewer, "gui-ban-changed", ban.name());
            return;
        }
        plugin.log().info(viewer.getName() + " " + (change > 0 ? "extended" : "shortened") + " the hardcore ban of "
                + ban.name() + " by " + DurationFormatter.format(Math.abs(change)) + "; it now ends in "
                + DurationFormatter.format(changed.get().remainingMillis(now)));
        plugin.text().send(viewer, plugin.messages().get("gui-expiry-changed"), Messages.placeholders(
                "player", ban.name(), "time", plugin.messages().duration(changed.get().remainingMillis(now))));
        later(viewer, () -> viewer.openInventory(banInventory(changed.get(), menu.returnPage)));
    }

    /** Milliseconds the button at {@code slot} adds (negative: removes); 0 for none. */
    private long stepAt(int slot) {
        List<Long> steps = plugin.settings().adminGui().stepsMs();
        int shorten = SLOT_SHORTEN_FIRST - slot;
        if (shorten >= 0 && shorten < steps.size()) {
            return -steps.get(shorten);
        }
        int extend = slot - SLOT_EXTEND_FIRST;
        if (extend >= 0 && extend < steps.size()) {
            return steps.get(extend);
        }
        return 0;
    }

    /** The player's active ban if it is still the one that was drawn. */
    private Optional<Ban> current(Ban drawn) {
        return plugin.service().activeBan(drawn.uuid()).filter(ban -> ban.createdAt() == drawn.createdAt());
    }

    /**
     * Opening or closing an inventory inside its own click event is not allowed; the next tick
     * on the viewer's thread is.
     */
    private void later(Player viewer, Runnable action) {
        plugin.scheduler().runForEntity(viewer, () -> {
            if (viewer.isOnline()) {
                action.run();
            }
        }, null);
    }

    private void send(Player viewer, String key, String player) {
        plugin.text().send(viewer, plugin.messages().get(key), Messages.placeholders("player", player));
    }
}
