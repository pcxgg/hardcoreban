package sh.pcx.hardcoreban.common.config;

/**
 * The {@code lives} section. With lives off, every counted death bans (1.1.x behaviour).
 *
 * @param enabled         deaths cost a life; only the death that takes the last one bans
 * @param starting        lives a player has before their first counted death
 * @param max             upper bound for regeneration, admin changes and killer rewards
 * @param afterBan        lives a player gets back with a ban; -1 means the starting lives
 * @param regenIntervalMs one regeneration step every this many milliseconds; 0 = off
 * @param regenAmount     lives gained per regeneration step
 */
public record LivesSettings(boolean enabled, int starting, int max, int afterBan, long regenIntervalMs,
                            int regenAmount) {

    public static final LivesSettings OFF = new LivesSettings(false, 3, 3, -1, 0, 1);

    static LivesSettings read(ConfigReader reader) {
        boolean enabled = reader.bool("lives.enabled", false);
        int starting = reader.integer("lives.starting", 3, 1, 1000);
        int max = reader.integer("lives.max", starting, 1, 1000);
        if (max < starting) {
            reader.problem("lives.max: " + max + " is below lives.starting (" + starting + "), using " + starting);
            max = starting;
        }
        int afterBan = reader.has("lives.after-ban") ? reader.integer("lives.after-ban", -1, 1, 1000) : -1;
        long regen = reader.millisOrOff("lives.regeneration.every", "0");
        if (regen == Long.MAX_VALUE) {
            regen = 0;
        }
        int amount = reader.integer("lives.regeneration.amount", 1, 1, 1000);
        return new LivesSettings(enabled, starting, max, afterBan, regen, amount);
    }
}
