package sh.pcx.hardcoreban.common.model;

/** Why a ban ended. Stored by name; unknown names read back as {@link #OTHER}. */
public enum LiftType {
    /** The ban ran out. */
    EXPIRED,
    /** An admin lifted it. */
    PARDONED,
    /** A player or admin revived the player (command or revive item). */
    REVIVED,
    /** A newer ban for the same player replaced it. */
    REPLACED,
    /** Removed outside this server (another server or a manual database edit). */
    OTHER;

    public static LiftType parse(String name) {
        if (name != null) {
            for (LiftType type : values()) {
                if (type.name().equalsIgnoreCase(name)) {
                    return type;
                }
            }
        }
        return OTHER;
    }
}
