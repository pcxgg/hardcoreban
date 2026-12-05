package sh.pcx.hardcoreban.common.config;

/**
 * The {@code lives.killer-reward} section: a player who kills another player gains a life.
 * Only applies while lives are on.
 *
 * @param enabled    off by default
 * @param amount     lives gained per rewarded kill (capped at the killer's maximum)
 * @param cooldownMs a kill of the same victim is rewarded at most once in this time; 0 = always
 */
public record KillerRewardSettings(boolean enabled, int amount, long cooldownMs) {

    static KillerRewardSettings read(ConfigReader reader) {
        return new KillerRewardSettings(
                reader.bool("lives.killer-reward.enabled", false),
                reader.integer("lives.killer-reward.amount", 1, 1, 1000),
                reader.millisOrOff("lives.killer-reward.same-victim-cooldown", "1h"));
    }
}
