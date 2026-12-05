package sh.pcx.hardcoreban.common.config;

import java.util.Locale;

/**
 * The {@code spectator-mode} section: instead of being kicked and kept out, a player whose
 * death bans stays online as a spectator until the ban ends, and is then put back into the
 * game at {@link #restoreAt}. Bans issued with {@code /hardcoreban ban} always keep the player
 * out.
 *
 * @param enabled   off by default (1.1.x behaviour: kick and refuse logins)
 * @param restoreAt where the player is put when the spectator time ends
 * @param location  the place for {@link RestoreAt#LOCATION}, null otherwise
 */
public record SpectatorSettings(boolean enabled, RestoreAt restoreAt, Place location) {

    public static final SpectatorSettings OFF = new SpectatorSettings(false, RestoreAt.DEATH, null);

    /** Where a spectator is put back into the game. */
    public enum RestoreAt {
        /** Where they last died; the hardcore spawn if unknown or below the world. */
        DEATH,
        /** The spawn of the first loaded hardcore world. */
        SPAWN,
        /** Their bed or respawn anchor; the hardcore spawn if they have none. */
        BED,
        /** Wherever they flew to as a spectator. */
        STAY,
        /** The configured {@code spectator-mode.location}. */
        LOCATION
    }

    /** A configured place: {@code "<world> <x> <y> <z> [yaw pitch]"}. */
    public record Place(String world, double x, double y, double z, float yaw, float pitch) {

        /** @throws IllegalArgumentException with a readable reason */
        public static Place parse(String text) {
            String[] parts = text == null ? new String[0] : text.trim().split("[\\s,]+");
            if (parts.length != 4 && parts.length != 6) {
                throw new IllegalArgumentException("expected '<world> <x> <y> <z>' or '<world> <x> <y> <z> <yaw> "
                        + "<pitch>'");
            }
            try {
                return new Place(parts[0], Double.parseDouble(parts[1]), Double.parseDouble(parts[2]),
                        Double.parseDouble(parts[3]), parts.length == 6 ? Float.parseFloat(parts[4]) : 0f,
                        parts.length == 6 ? Float.parseFloat(parts[5]) : 0f);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("'" + text.trim() + "' has a coordinate that is not a number");
            }
        }
    }

    static SpectatorSettings read(ConfigReader reader) {
        boolean enabled = reader.bool("spectator-mode.enabled", false);
        String name = reader.string("spectator-mode.restore-at", "death").trim().toUpperCase(Locale.ROOT);
        RestoreAt restoreAt;
        try {
            restoreAt = RestoreAt.valueOf(name);
        } catch (IllegalArgumentException e) {
            reader.problem("spectator-mode.restore-at: '" + name.toLowerCase(Locale.ROOT)
                    + "' is not death, spawn, bed, stay or location, using death");
            restoreAt = RestoreAt.DEATH;
        }
        Place place = null;
        if (restoreAt == RestoreAt.LOCATION) {
            try {
                place = Place.parse(reader.string("spectator-mode.location", ""));
            } catch (IllegalArgumentException e) {
                reader.problem("spectator-mode.location: " + e.getMessage() + ", using spawn");
                restoreAt = RestoreAt.SPAWN;
            }
        }
        return new SpectatorSettings(enabled, restoreAt, place);
    }
}
