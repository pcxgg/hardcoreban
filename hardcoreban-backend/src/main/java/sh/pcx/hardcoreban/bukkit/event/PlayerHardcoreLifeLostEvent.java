package sh.pcx.hardcoreban.bukkit.event;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A counted hardcore death cost a player a life (only while lives are on). Fired after the
 * fact on the player's own thread. When the life was the last one it fires after
 * {@link PlayerHardcoreBanEvent}, and only if that event was not cancelled (a cancelled ban
 * costs no life).
 */
public final class PlayerHardcoreLifeLostEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final int livesLeft;
    private final boolean lastLife;
    private final boolean combatLog;

    public PlayerHardcoreLifeLostEvent(Player player, int livesLeft, boolean lastLife, boolean combatLog) {
        super(!Bukkit.isPrimaryThread());
        this.player = player;
        this.livesLeft = livesLeft;
        this.lastLife = lastLife;
        this.combatLog = combatLog;
    }

    public Player getPlayer() {
        return player;
    }

    public UUID getPlayerId() {
        return player.getUniqueId();
    }

    /** Lives after this death; 0 when it was the last one. */
    public int getLivesLeft() {
        return livesLeft;
    }

    /** True when this death took the last life and leads to a ban. */
    public boolean isLastLife() {
        return lastLife;
    }

    /** True when the player left while in combat rather than actually dying. */
    public boolean isCombatLog() {
        return combatLog;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
