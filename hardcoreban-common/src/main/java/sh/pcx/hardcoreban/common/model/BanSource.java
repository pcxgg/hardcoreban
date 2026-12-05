package sh.pcx.hardcoreban.common.model;

/** What issued a ban. Stored by name; unknown names read back as {@link #OTHER}. */
public enum BanSource {
    /** The player died in a hardcore world. */
    DEATH,
    /** The player quit while combat-tagged; counted as a death. */
    COMBAT_LOG,
    /** An admin ran {@code /hardcoreban ban}. */
    ADMIN,
    /** Imported from the 1.1.x {@code hardcoreban_bans} table. */
    LEGACY,
    /** Written by a newer version or another tool. */
    OTHER;

    public static BanSource parse(String name) {
        if (name != null) {
            for (BanSource source : values()) {
                if (source.name().equalsIgnoreCase(name)) {
                    return source;
                }
            }
        }
        return OTHER;
    }
}
