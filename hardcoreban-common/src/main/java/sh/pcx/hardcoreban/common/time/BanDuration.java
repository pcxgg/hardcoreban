package sh.pcx.hardcoreban.common.time;

import java.time.Duration;
import sh.pcx.hardcoreban.common.model.Ban;

/** A ban length: either a positive {@link Duration} or permanent. */
public final class BanDuration {

    private static final BanDuration PERMANENT = new BanDuration(null);

    private final Duration duration;

    private BanDuration(Duration duration) {
        this.duration = duration;
    }

    public static BanDuration permanent() {
        return PERMANENT;
    }

    public static BanDuration of(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("duration must be positive");
        }
        return new BanDuration(duration);
    }

    public boolean isPermanent() {
        return duration == null;
    }

    /** Length in milliseconds; {@link Ban#PERMANENT} when permanent or too large for a long. */
    public long toMillis() {
        if (duration == null) {
            return Ban.PERMANENT;
        }
        try {
            return duration.toMillis();
        } catch (ArithmeticException e) {
            return Ban.PERMANENT;
        }
    }

    /** Expiry for a ban issued at {@code now}; saturates to {@link Ban#PERMANENT} on overflow. */
    public long expiryFrom(long now) {
        long millis = toMillis();
        if (millis == Ban.PERMANENT) {
            return Ban.PERMANENT;
        }
        long expiry = now + millis;
        return expiry < now ? Ban.PERMANENT : expiry;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BanDuration that && java.util.Objects.equals(duration, that.duration);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hashCode(duration);
    }

    /** Canonical text form that {@link DurationParser#parse} reads back. */
    @Override
    public String toString() {
        return duration == null ? "permanent" : DurationFormatter.compact(toMillis());
    }
}
