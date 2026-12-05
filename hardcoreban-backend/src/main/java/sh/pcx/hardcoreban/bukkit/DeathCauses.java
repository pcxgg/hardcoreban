package sh.pcx.hardcoreban.bukkit;

import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;

/** Classifies how a player died, from the last damage they took. */
public final class DeathCauses {

    public static final String PLAYER = "PLAYER";
    public static final String MOB = "MOB";
    public static final String ENVIRONMENT = "ENVIRONMENT";
    public static final String VOID = "VOID";
    public static final String OTHER = "OTHER";
    /** The cause recorded for a combat-log quit. */
    public static final String COMBAT_LOG = "COMBAT_LOG";

    /**
     * @param cause      the damage cause name (or {@link #COMBAT_LOG})
     * @param category   PLAYER, MOB, ENVIRONMENT, VOID or OTHER
     * @param killerName killer name for player and mob deaths, may be null
     * @param killer     the killing player, null if none
     */
    public record Death(String cause, String category, String killerName, UUID killer) {
    }

    /** The death a combat-log quit counts as. */
    public static Death combatLog(CombatTracker.Tag tag) {
        return new Death(COMBAT_LOG, tag.category(), tag.attackerName(), tag.attacker());
    }

    /** The entity that dealt the damage, following a projectile to its shooter. */
    public static Entity attacker(Entity damager) {
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
            return shooter;
        }
        return damager;
    }

    private DeathCauses() {
    }

    public static Death of(Player player) {
        EntityDamageEvent last = player.getLastDamageCause();
        Player killer = player.getKiller();
        String cause = last == null ? "UNKNOWN" : last.getCause().name();
        if (killer != null) {
            return new Death(cause, PLAYER, killer.getName(), killer.getUniqueId());
        }
        if (last instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = attacker(byEntity.getDamager());
            if (damager instanceof Player playerKiller) {
                return new Death(cause, PLAYER, playerKiller.getName(), playerKiller.getUniqueId());
            }
            return new Death(cause, MOB, damager.getType().name(), null);
        }
        if (last == null) {
            return new Death(cause, OTHER, null, null);
        }
        if (last.getCause() == EntityDamageEvent.DamageCause.VOID) {
            return new Death(cause, VOID, null, null);
        }
        return new Death(cause, ENVIRONMENT, null, null);
    }
}
