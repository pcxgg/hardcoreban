package sh.pcx.hardcoreban.common.model;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Per-player hardcore state and counters (one row of the players table). Immutable; use the
 * {@code with...} methods.
 *
 * @param lives             lives left, or {@link #UNSET} if the player was never touched (the
 *                          configured starting lives apply)
 * @param livesUpdatedAt    when lives last changed; baseline for regeneration
 * @param banLevel          escalation level reached (0 = never banned / fully decayed)
 * @param lastDeathAt       last counted death, 0 if none; baseline for level decay
 * @param lastDeathCause    cause of that death, may be null
 * @param lifeStartedAt     when the current life began (first join or return from a ban), 0 if
 *                          unknown
 * @param longestSurvivalMs longest completed life
 * @param deaths            counted hardcore deaths
 * @param bans              hardcore bans received
 * @param firstJoinAt       first time the plugin saw the player, 0 if unknown; baseline for the
 *                          new-player grace period
 * @param pluginSpectator   this plugin put the player into spectator mode and has not restored
 *                          them yet; staff in spectator are never touched
 * @param returnPending     a ban ended and the player has not been back since (drives the
 *                          "first return" command hook)
 * @param actionBar         per-player action-bar preference, null = the configured default
 * @param bossBar           per-player boss-bar preference, null = the configured default
 */
public record PlayerStats(UUID uuid, String name, int lives, long livesUpdatedAt, int banLevel,
                          long lastDeathAt, String lastDeathCause, long lifeStartedAt,
                          long longestSurvivalMs, int deaths, int bans, long firstJoinAt,
                          boolean pluginSpectator, boolean returnPending, Boolean actionBar,
                          Boolean bossBar) {

    public static final int UNSET = -1;

    /**
     * The parts of a player's row that change together. Storage writes only the parts a change
     * touched, so two servers changing different parts of one player both keep their change.
     */
    public enum Field {
        NAME, LIVES, BAN_LEVEL, LAST_DEATH, LIFE_STARTED_AT, LONGEST_SURVIVAL, DEATHS, BANS, FIRST_JOIN,
        PLUGIN_SPECTATOR, RETURN_PENDING, ACTION_BAR, BOSS_BAR
    }

    /** The fields in which this differs from {@code before}. */
    public Set<Field> changesFrom(PlayerStats before) {
        Set<Field> changed = EnumSet.noneOf(Field.class);
        if (!Objects.equals(name, before.name)) {
            changed.add(Field.NAME);
        }
        if (lives != before.lives || livesUpdatedAt != before.livesUpdatedAt) {
            changed.add(Field.LIVES);
        }
        if (banLevel != before.banLevel) {
            changed.add(Field.BAN_LEVEL);
        }
        if (lastDeathAt != before.lastDeathAt || !Objects.equals(lastDeathCause, before.lastDeathCause)) {
            changed.add(Field.LAST_DEATH);
        }
        if (lifeStartedAt != before.lifeStartedAt) {
            changed.add(Field.LIFE_STARTED_AT);
        }
        if (longestSurvivalMs != before.longestSurvivalMs) {
            changed.add(Field.LONGEST_SURVIVAL);
        }
        if (deaths != before.deaths) {
            changed.add(Field.DEATHS);
        }
        if (bans != before.bans) {
            changed.add(Field.BANS);
        }
        if (firstJoinAt != before.firstJoinAt) {
            changed.add(Field.FIRST_JOIN);
        }
        if (pluginSpectator != before.pluginSpectator) {
            changed.add(Field.PLUGIN_SPECTATOR);
        }
        if (returnPending != before.returnPending) {
            changed.add(Field.RETURN_PENDING);
        }
        if (!Objects.equals(actionBar, before.actionBar)) {
            changed.add(Field.ACTION_BAR);
        }
        if (!Objects.equals(bossBar, before.bossBar)) {
            changed.add(Field.BOSS_BAR);
        }
        return changed;
    }

    /** This with {@code fields} taken from {@code source} (the same player). */
    public PlayerStats withFields(PlayerStats source, Set<Field> fields) {
        return new PlayerStats(uuid,
                fields.contains(Field.NAME) ? source.name : name,
                fields.contains(Field.LIVES) ? source.lives : lives,
                fields.contains(Field.LIVES) ? source.livesUpdatedAt : livesUpdatedAt,
                fields.contains(Field.BAN_LEVEL) ? source.banLevel : banLevel,
                fields.contains(Field.LAST_DEATH) ? source.lastDeathAt : lastDeathAt,
                fields.contains(Field.LAST_DEATH) ? source.lastDeathCause : lastDeathCause,
                fields.contains(Field.LIFE_STARTED_AT) ? source.lifeStartedAt : lifeStartedAt,
                fields.contains(Field.LONGEST_SURVIVAL) ? source.longestSurvivalMs : longestSurvivalMs,
                fields.contains(Field.DEATHS) ? source.deaths : deaths,
                fields.contains(Field.BANS) ? source.bans : bans,
                fields.contains(Field.FIRST_JOIN) ? source.firstJoinAt : firstJoinAt,
                fields.contains(Field.PLUGIN_SPECTATOR) ? source.pluginSpectator : pluginSpectator,
                fields.contains(Field.RETURN_PENDING) ? source.returnPending : returnPending,
                fields.contains(Field.ACTION_BAR) ? source.actionBar : actionBar,
                fields.contains(Field.BOSS_BAR) ? source.bossBar : bossBar);
    }

    public static PlayerStats empty(UUID uuid, String name) {
        return new PlayerStats(uuid, name, UNSET, 0, 0, 0, null, 0, 0, 0, 0, 0, false, false, null, null);
    }

    public PlayerStats withName(String newName) {
        return new PlayerStats(uuid, newName, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, returnPending,
                actionBar, bossBar);
    }

    public PlayerStats withLives(int newLives, long now) {
        return new PlayerStats(uuid, name, newLives, now, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, returnPending,
                actionBar, bossBar);
    }

    public PlayerStats withBanLevel(int level) {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, level, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, returnPending,
                actionBar, bossBar);
    }

    public PlayerStats withLifeStartedAt(long startedAt) {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                startedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, returnPending,
                actionBar, bossBar);
    }

    /** Records the first sighting; keeps an earlier value. */
    public PlayerStats withFirstJoin(long at) {
        if (firstJoinAt > 0) {
            return this;
        }
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, at, pluginSpectator, returnPending,
                actionBar, bossBar);
    }

    public PlayerStats withPluginSpectator(boolean value) {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, value, returnPending,
                actionBar, bossBar);
    }

    public PlayerStats withReturnPending(boolean value) {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, value,
                actionBar, bossBar);
    }

    /** @param value null to fall back to the configured default */
    public PlayerStats withActionBar(Boolean value) {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, returnPending,
                value, bossBar);
    }

    /** @param value null to fall back to the configured default */
    public PlayerStats withBossBar(Boolean value) {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans, firstJoinAt, pluginSpectator, returnPending,
                actionBar, value);
    }

    /** Counts a death at {@code now}, closing the current life for the survival record. */
    public PlayerStats withDeath(long now, String cause) {
        long survived = currentSurvivalMs(now);
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, now, cause, now,
                Math.max(longestSurvivalMs, survived), deaths + 1, bans, firstJoinAt, pluginSpectator,
                returnPending, actionBar, bossBar);
    }

    public PlayerStats withBanCounted() {
        return new PlayerStats(uuid, name, lives, livesUpdatedAt, banLevel, lastDeathAt, lastDeathCause,
                lifeStartedAt, longestSurvivalMs, deaths, bans + 1, firstJoinAt, pluginSpectator, returnPending,
                actionBar, bossBar);
    }

    /** Lives left, with {@code startingLives} standing in for a player never touched. */
    public int livesOr(int startingLives) {
        return lives == UNSET ? startingLives : lives;
    }

    /** Length of the life in progress at {@code now}, 0 if unknown. */
    public long currentSurvivalMs(long now) {
        return lifeStartedAt > 0 && now > lifeStartedAt ? now - lifeStartedAt : 0;
    }
}
