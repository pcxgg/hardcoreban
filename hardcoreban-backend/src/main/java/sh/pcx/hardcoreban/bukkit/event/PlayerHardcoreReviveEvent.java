package sh.pcx.hardcoreban.bukkit.event;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import sh.pcx.hardcoreban.common.model.Ban;

/**
 * A banned player is about to be revived, by {@code /hardcoreban revive} or with the revive
 * item. Cancelling it keeps the ban (and the item and experience are not taken). Fired on the
 * reviver's thread (the player's entity thread, or the global thread for the console). A
 * successful revive is followed by {@link PlayerHardcoreUnbanEvent} with type REVIVED.
 */
public final class PlayerHardcoreReviveEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Ban ban;
    private final String reviverName;
    private final Player reviver;
    private final boolean itemUsed;
    private final String reason;
    private boolean cancelled;

    /**
     * @param reviverName who revives (a player name or "CONSOLE")
     * @param reviver     the reviving player, null for the console
     * @param itemUsed    true when the revive costs a revive item
     * @param reason      given reason, may be null
     */
    public PlayerHardcoreReviveEvent(Ban ban, String reviverName, Player reviver, boolean itemUsed, String reason) {
        super(!Bukkit.isPrimaryThread());
        this.ban = ban;
        this.reviverName = reviverName;
        this.reviver = reviver;
        this.itemUsed = itemUsed;
        this.reason = reason;
    }

    /** The ban that the revive lifts. */
    public Ban getBan() {
        return ban;
    }

    public UUID getPlayerId() {
        return ban.uuid();
    }

    public String getPlayerName() {
        return ban.name();
    }

    public String getReviverName() {
        return reviverName;
    }

    /** The reviving player, null when the console revives. */
    public Player getReviver() {
        return reviver;
    }

    /** True when a player revives with the revive item rather than staff permission. */
    public boolean isItemUsed() {
        return itemUsed;
    }

    public String getReason() {
        return reason;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
