package sh.pcx.hardcoreban.bukkit.listener;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import sh.pcx.hardcoreban.bukkit.CombatTracker;
import sh.pcx.hardcoreban.bukkit.DeathCauses;
import sh.pcx.hardcoreban.bukkit.Enforcement;
import sh.pcx.hardcoreban.bukkit.HardcoreBanPlugin;
import sh.pcx.hardcoreban.bukkit.config.Messages;
import sh.pcx.hardcoreban.common.config.CombatLogSettings;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.rules.DeathRules;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/**
 * The combat-log rule: a hit in a hardcore world tags the victim, and leaving while tagged
 * counts as a death. A kick or a server shutdown never counts. Every handler runs on the
 * thread of the player concerned.
 */
public final class CombatListener implements Listener {

    private final HardcoreBanPlugin plugin;
    private final Enforcement enforcement;
    private final CombatTracker tracker;

    public CombatListener(HardcoreBanPlugin plugin, Enforcement enforcement, CombatTracker tracker) {
        this.plugin = plugin;
        this.enforcement = enforcement;
        this.tracker = tracker;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        CombatLogSettings settings = plugin.settings().combatLog();
        if (!settings.enabled() || !(event.getEntity() instanceof Player victim)) {
            return;
        }
        Entity attacker = DeathCauses.attacker(event.getDamager());
        CombatTracker.Tag tag;
        long until = tracker.now() + settings.tagMs();
        if (attacker instanceof Player player) {
            if (player.getUniqueId().equals(victim.getUniqueId())) {
                return;
            }
            tag = new CombatTracker.Tag(until, player.getUniqueId(), player.getName(), DeathCauses.PLAYER);
        } else if (settings.includeMobs() && attacker instanceof LivingEntity) {
            tag = new CombatTracker.Tag(until, null, attacker.getType().name(), DeathCauses.MOB);
        } else {
            return;
        }
        if (!enforcement.deathsCount(victim) || inGrace(victim)) {
            return;
        }
        if (tracker.tag(victim.getUniqueId(), tag) && settings.warn()) {
            plugin.text().send(victim, plugin.messages().get("combat-tagged"),
                    Messages.placeholders("time", DurationFormatter.format(settings.tagMs())));
        }
    }

    private boolean inGrace(Player player) {
        PaperSettings settings = plugin.settings();
        PlayerStats stats = plugin.service().stats(player.getUniqueId()).orElse(null);
        return stats != null && DeathRules.inGrace(settings, stats, plugin.service().now());
    }

    /** A death ends combat; the death itself is counted by {@link PlayerListener}. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        tracker.clear(event.getEntity().getUniqueId());
    }

    /** A kicked player did not choose to leave. Fires before the quit. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKick(PlayerKickEvent event) {
        tracker.clear(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        tracker.take(player.getUniqueId()).ifPresent(tag -> {
            if (!plugin.settings().combatLog().enabled() || plugin.platform().isStopping() || player.isDead()) {
                return;
            }
            enforcement.onCombatLog(player, tag);
        });
    }
}
