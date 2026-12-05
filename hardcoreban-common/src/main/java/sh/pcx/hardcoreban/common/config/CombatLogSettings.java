package sh.pcx.hardcoreban.common.config;

/**
 * The {@code combat-log} section: leaving the server shortly after being hurt in a hardcore
 * world counts as a death. Being kicked and server shutdown never count.
 *
 * @param enabled     off by default
 * @param tagMs       how long a hit keeps the player tagged
 * @param includeMobs damage from mobs tags as well, not only damage from players
 * @param warn        tell the player when they become tagged
 */
public record CombatLogSettings(boolean enabled, long tagMs, boolean includeMobs, boolean warn) {

    static CombatLogSettings read(ConfigReader reader) {
        return new CombatLogSettings(
                reader.bool("combat-log.enabled", false),
                reader.integer("combat-log.tag-seconds", 15, 1, 3600) * 1000L,
                reader.bool("combat-log.include-mobs", false),
                reader.bool("combat-log.warn", true));
    }
}
