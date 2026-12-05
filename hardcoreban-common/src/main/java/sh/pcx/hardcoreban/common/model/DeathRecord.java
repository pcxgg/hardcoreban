package sh.pcx.hardcoreban.common.model;

import java.util.UUID;

/**
 * One counted hardcore death (one row of the deaths table).
 *
 * @param category       coarse cause class: PLAYER, MOB, ENVIRONMENT, VOID or OTHER
 * @param killer         killer name for player/mob deaths, may be null
 * @param killerUuid     the killing player, null unless killed by a player
 * @param killerRewarded whether the killer gained a life for this kill (drives the
 *                       same-victim cooldown)
 * @param livesLeft      lives after this death, -1 when lives are off
 * @param banned         whether this death led to a ban
 * @param combatLog      whether this was a combat-log quit rather than an actual death
 * @param survivalMs     how long the life that ended had lasted, 0 if unknown
 */
public record DeathRecord(UUID uuid, String name, long diedAt, DeathInfo death, String category,
                          String killer, UUID killerUuid, boolean killerRewarded, int livesLeft,
                          boolean banned, boolean combatLog, long survivalMs) {
}
