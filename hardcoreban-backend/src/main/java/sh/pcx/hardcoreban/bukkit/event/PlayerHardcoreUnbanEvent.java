package sh.pcx.hardcoreban.bukkit.event;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.LiftType;

/**
 * A player's hardcore ban ended: it expired, an admin lifted it, or another server removed it
 * ({@link #isRemote()}). Fired after the fact, on the global (main) thread.
 */
public final class PlayerHardcoreUnbanEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Ban ban;
    private final LiftType type;
    private final String liftedBy;
    private final String reason;
    private final boolean remote;

    /**
     * @param liftedBy who lifted it; null for expiry and remote changes
     * @param reason   given reason, may be null
     */
    public PlayerHardcoreUnbanEvent(Ban ban, LiftType type, String liftedBy, String reason, boolean remote) {
        super(!Bukkit.isPrimaryThread());
        this.ban = ban;
        this.type = type;
        this.liftedBy = liftedBy;
        this.reason = reason;
        this.remote = remote;
    }

    public UUID getPlayerId() {
        return ban.uuid();
    }

    public String getPlayerName() {
        return ban.name();
    }

    /** The ban that ended. */
    public Ban getBan() {
        return ban;
    }

    public LiftType getType() {
        return type;
    }

    public String getLiftedBy() {
        return liftedBy;
    }

    public String getReason() {
        return reason;
    }

    /** True when another server (or a database edit) ended the ban. */
    public boolean isRemote() {
        return remote;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
