package sh.pcx.hardcoreban.common.model;

/** How a ban is served. Stored by name; unknown names read back as {@link #BAN}. */
public enum BanMode {
    /** The player is kicked and refused at login until the ban ends (1.1.x behaviour). */
    BAN,
    /** The player stays online as a spectator until the timer ends. */
    SPECTATOR;

    public static BanMode parse(String name) {
        return name != null && name.equalsIgnoreCase("SPECTATOR") ? SPECTATOR : BAN;
    }
}
