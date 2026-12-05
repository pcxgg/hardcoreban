package sh.pcx.hardcoreban.bukkit.event;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;

/**
 * A player is about to be hardcore-banned, by a death or by {@code /hardcoreban ban}.
 * Cancelling it prevents the ban; {@link #setBan} replaces it (for example with another
 * expiry). Fired on the thread that owns the player (death) or the command's thread.
 */
public final class PlayerHardcoreBanEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private Ban ban;
    private boolean cancelled;

    /** @param player the online player, null when banning someone who is offline */
    public PlayerHardcoreBanEvent(Player player, Ban ban) {
        super(!Bukkit.isPrimaryThread());
        this.player = player;
        this.ban = Objects.requireNonNull(ban, "ban");
    }

    public UUID getPlayerId() {
        return ban.uuid();
    }

    public String getPlayerName() {
        return ban.name();
    }

    /** The online player, or null when the banned player is offline. */
    public Player getPlayer() {
        return player;
    }

    public Ban getBan() {
        return ban;
    }

    public BanSource getSource() {
        return ban.source();
    }

    /** Replaces the ban that will be issued. It must be for the same player. */
    public void setBan(Ban ban) {
        Objects.requireNonNull(ban, "ban");
        if (!ban.uuid().equals(this.ban.uuid())) {
            throw new IllegalArgumentException("the replacement ban is for another player");
        }
        this.ban = ban;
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
