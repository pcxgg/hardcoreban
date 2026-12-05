package sh.pcx.hardcoreban.common.config;

import java.util.Locale;

/**
 * The {@code death-causes} section: which kinds of death count. A death that does not count
 * costs no life and never bans.
 */
public record DeathCauseFilter(boolean player, boolean entity, boolean environment, boolean voidDeaths,
                               boolean other) {

    public static final DeathCauseFilter ALL = new DeathCauseFilter(true, true, true, true, true);

    /** @param category PLAYER, MOB, ENVIRONMENT, VOID or OTHER (anything else counts as OTHER) */
    public boolean counts(String category) {
        return switch (category == null ? "OTHER" : category.toUpperCase(Locale.ROOT)) {
            case "PLAYER" -> player;
            case "MOB" -> entity;
            case "ENVIRONMENT" -> environment;
            case "VOID" -> voidDeaths;
            default -> other;
        };
    }

    static DeathCauseFilter read(ConfigReader reader) {
        DeathCauseFilter filter = new DeathCauseFilter(
                reader.bool("death-causes.player", true),
                reader.bool("death-causes.entity", true),
                reader.bool("death-causes.environment", true),
                reader.bool("death-causes.void", true),
                reader.bool("death-causes.other", true));
        if (!filter.player && !filter.entity && !filter.environment && !filter.voidDeaths && !filter.other) {
            reader.problem("death-causes: every cause is off, so no death will ever be counted");
        }
        return filter;
    }
}
