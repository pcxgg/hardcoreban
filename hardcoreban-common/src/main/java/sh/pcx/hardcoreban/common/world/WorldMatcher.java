package sh.pcx.hardcoreban.common.world;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Decides whether a death in a given world counts as a hardcore death.
 *
 * <p>Worlds are matched by name, case-insensitively. With {@code includeDimensions} a listed
 * world also covers the Nether and End that the server creates for it, which Bukkit names
 * {@code <world>_nether} and {@code <world>_the_end}. 1.1.x compared against a single exact
 * name, so with the default {@code hardcore-world: world} a death in {@code world_nether}
 * was never banned.
 */
public final class WorldMatcher {

    private static final String[] DIMENSION_SUFFIXES = {"_nether", "_the_end"};

    private final boolean allWorlds;
    private final boolean includeDimensions;
    private final Set<String> worlds;

    public WorldMatcher(boolean allWorlds, Collection<String> worlds, boolean includeDimensions) {
        this.allWorlds = allWorlds;
        this.includeDimensions = includeDimensions;
        Set<String> names = new LinkedHashSet<>();
        for (String world : worlds) {
            if (world != null && !world.isBlank()) {
                names.add(world.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.worlds = Set.copyOf(names);
    }

    public boolean matches(String worldName) {
        if (allWorlds) {
            return true;
        }
        if (worldName == null) {
            return false;
        }
        String name = worldName.toLowerCase(Locale.ROOT);
        if (worlds.contains(name)) {
            return true;
        }
        if (includeDimensions) {
            for (String suffix : DIMENSION_SUFFIXES) {
                if (name.endsWith(suffix)
                        && worlds.contains(name.substring(0, name.length() - suffix.length()))) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean allWorlds() {
        return allWorlds;
    }

    public boolean includeDimensions() {
        return includeDimensions;
    }

    /** Lower-cased configured world names. */
    public Set<String> worlds() {
        return worlds;
    }
}
