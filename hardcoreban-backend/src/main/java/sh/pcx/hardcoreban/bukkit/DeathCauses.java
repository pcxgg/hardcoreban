package sh.pcx.hardcoreban.bukkit;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;

/** Classifies how a player died, from the last damage they took. */
final class DeathCauses {

    static final String PLAYER = "PLAYER";
    static final String MOB = "MOB";
    static final String ENVIRONMENT = "ENVIRONMENT";
    static final String VOID = "VOID";
    static final String OTHER = "OTHER";

    /** @param killer the killing player, null if none */
    record Death(String cause, String category, String killerName, Player killer) {
    }

    private DeathCauses() {
    }

    static Death of(Player player) {
        EntityDamageEvent last = player.getLastDamageCause();
        Player killer = player.getKiller();
        String cause = last == null ? "UNKNOWN" : last.getCause().name();
        if (killer != null) {
            return new Death(cause, PLAYER, killer.getName(), killer);
        }
        if (last instanceof EntityDamageByEntityEvent byEntity) {
            Entity damager = byEntity.getDamager();
            if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) {
                damager = shooter;
            }
            if (damager instanceof Player playerKiller) {
                return new Death(cause, PLAYER, playerKiller.getName(), playerKiller);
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
