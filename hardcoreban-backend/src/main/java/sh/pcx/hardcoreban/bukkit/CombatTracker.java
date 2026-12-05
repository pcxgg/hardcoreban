package sh.pcx.hardcoreban.bukkit;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Who is in combat, for the combat-log rule. Thread-safe: on Folia, damage events for
 * different players arrive on different region threads.
 */
public final class CombatTracker {

    /**
     * @param until        when the tag runs out (local clock)
     * @param attacker     the attacking player, null for a mob
     * @param attackerName the attacker's name or entity type
     * @param category     PLAYER or MOB
     */
    public record Tag(long until, UUID attacker, String attackerName, String category) {
    }

    private final ConcurrentHashMap<UUID, Tag> tags = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    public CombatTracker(LongSupplier clock) {
        this.clock = clock;
    }

    public long now() {
        return clock.getAsLong();
    }

    /**
     * Tags (or re-tags) {@code victim}.
     *
     * @return true when the player was not in combat before, so they should be warned
     */
    public boolean tag(UUID victim, Tag tag) {
        Tag previous = tags.put(victim, tag);
        return previous == null || previous.until() <= now();
    }

    /** The player's tag if it has not run out. */
    public Optional<Tag> active(UUID player) {
        Tag tag = tags.get(player);
        return tag != null && tag.until() > now() ? Optional.of(tag) : Optional.empty();
    }

    /** Removes and returns the player's tag if it has not run out. */
    public Optional<Tag> take(UUID player) {
        Tag tag = tags.remove(player);
        return tag != null && tag.until() > now() ? Optional.of(tag) : Optional.empty();
    }

    public void clear(UUID player) {
        tags.remove(player);
    }

    public void clearAll() {
        tags.clear();
    }
}
