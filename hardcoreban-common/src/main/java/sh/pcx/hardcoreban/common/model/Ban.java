package sh.pcx.hardcoreban.common.model;

import java.util.Objects;
import java.util.UUID;

/**
 * An active hardcore ban.
 *
 * <p>All timestamps are epoch milliseconds on the storage clock (see
 * {@code BanService#now()}): the database server's clock for MySQL/MariaDB, the local clock
 * for SQLite.
 *
 * @param uuid      banned player
 * @param name      last known player name
 * @param createdAt when the ban was issued
 * @param expiresAt when the ban ends, or {@link #PERMANENT}
 * @param source    what issued the ban
 * @param mode      whether the player is kept out or kept online as a spectator
 * @param banLevel  escalation level the duration was taken from, 0 when not escalated
 * @param reason    free-text reason, may be null
 * @param bannedBy  name of the issuer ("death", "console", a player name), may be null
 * @param death     where and how the player died, null for admin bans and for bans loaded
 *                  from the active table (death details live in the history table)
 */
public record Ban(UUID uuid, String name, long createdAt, long expiresAt, BanSource source,
                  BanMode mode, int banLevel, String reason, String bannedBy, DeathInfo death) {

    /** In-memory marker for a ban without an end; stored as SQL NULL. */
    public static final long PERMANENT = Long.MAX_VALUE;

    public Ban {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(source, "source");
        mode = mode == null ? BanMode.BAN : mode;
        name = name == null || name.isBlank() ? uuid.toString() : name;
    }

    /** A plain kept-out ban without escalation or death details. */
    public static Ban simple(UUID uuid, String name, long createdAt, long expiresAt, BanSource source,
                             String reason, String bannedBy) {
        return new Ban(uuid, name, createdAt, expiresAt, source, BanMode.BAN, 0, reason, bannedBy, null);
    }

    public Ban withExpiry(long newExpiresAt) {
        return new Ban(uuid, name, createdAt, newExpiresAt, source, mode, banLevel, reason, bannedBy, death);
    }

    /** True when the player must be kept off the server (and off hardcore servers on a proxy). */
    public boolean keepsOut() {
        return mode == BanMode.BAN;
    }

    public boolean isPermanent() {
        return expiresAt == PERMANENT;
    }

    public boolean isExpired(long now) {
        return !isPermanent() && expiresAt <= now;
    }

    /** Milliseconds left at {@code now}; 0 when expired, {@link #PERMANENT} when permanent. */
    public long remainingMillis(long now) {
        return isPermanent() ? PERMANENT : Math.max(0L, expiresAt - now);
    }

    /** Total length of the ban in milliseconds, or -1 when permanent. */
    public long durationMillis() {
        return isPermanent() ? -1L : Math.max(0L, expiresAt - createdAt);
    }
}
