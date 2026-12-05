package sh.pcx.hardcoreban.common.rules;

import java.util.List;
import java.util.function.Predicate;
import sh.pcx.hardcoreban.common.config.EscalationSettings;
import sh.pcx.hardcoreban.common.config.LivesSettings;
import sh.pcx.hardcoreban.common.config.PaperSettings;
import sh.pcx.hardcoreban.common.config.RankSettings;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.time.BanDuration;

/**
 * What a hardcore death costs: the death-cause filter, the new-player grace period, lives
 * (with regeneration), escalating ban lengths (with decay) and rank overrides. Pure functions
 * of the settings, the player's stored data and the time, so they can be tested without a
 * server.
 */
public final class DeathRules {

    public enum Result {
        /** The kind of death is switched off in {@code death-causes}; nothing changes. */
        CAUSE_IGNORED,
        /** The player is still in their grace period; nothing changes. */
        GRACE,
        /** A life was lost and lives remain; no ban. */
        LIFE_LOST,
        /** The death bans. */
        BANNED
    }

    /**
     * @param stats     the player's data after the death (unchanged when not counted)
     * @param livesLeft lives after the death; -1 when lives are off
     * @param duration  ban length when {@link Result#BANNED}, else null
     * @param banLevel  escalation level of the ban; 0 in constant mode or without a ban
     */
    public record Outcome(Result result, PlayerStats stats, int livesLeft, BanDuration duration, int banLevel) {

        public boolean counted() {
            return result == Result.LIFE_LOST || result == Result.BANNED;
        }

        public boolean banned() {
            return result == Result.BANNED;
        }
    }

    private DeathRules() {
    }

    /** The highest-priority rank the player holds, or null. */
    public static RankSettings rank(List<RankSettings> ranks, Predicate<String> hasPermission) {
        RankSettings best = null;
        for (RankSettings rank : ranks) {
            if ((best == null || rank.priority() > best.priority()) && hasPermission.test(rank.permission())) {
                best = rank;
            }
        }
        return best;
    }

    public static int startingLives(LivesSettings lives, RankSettings rank) {
        return rank != null && rank.lives() > 0 ? rank.lives() : lives.starting();
    }

    public static int maxLives(LivesSettings lives, RankSettings rank) {
        return rank != null && rank.lives() > 0 ? rank.lives() : lives.max();
    }

    /** Lives a player gets back with a ban. */
    public static int livesAfterBan(LivesSettings lives, RankSettings rank) {
        int after = lives.afterBan() > 0 ? lives.afterBan() : startingLives(lives, rank);
        return Math.min(after, maxLives(lives, rank));
    }

    /** The player's current lives, starting lives standing in for a new player. */
    public static int lives(PaperSettings settings, RankSettings rank, PlayerStats stats) {
        return stats.livesOr(startingLives(settings.lives(), rank));
    }

    /**
     * Applies regeneration up to {@code now}: one step per full interval since lives last
     * changed, never above the maximum. Returns {@code stats} itself when nothing changes.
     */
    public static PlayerStats regenerate(PaperSettings settings, RankSettings rank, PlayerStats stats, long now) {
        LivesSettings lives = settings.lives();
        if (!lives.enabled() || lives.regenIntervalMs() <= 0 || stats.lives() == PlayerStats.UNSET) {
            return stats;
        }
        int max = maxLives(lives, rank);
        if (stats.lives() >= max || now <= stats.livesUpdatedAt()) {
            return stats;
        }
        long steps = (now - stats.livesUpdatedAt()) / lives.regenIntervalMs();
        if (steps <= 0) {
            return stats;
        }
        long gained = Math.min(steps, max) * lives.regenAmount();
        int newLives = (int) Math.min(max, stats.lives() + gained);
        // At the maximum the clock restarts; below it the partial interval is kept.
        long baseline = newLives >= max ? now : stats.livesUpdatedAt() + steps * lives.regenIntervalMs();
        return stats.withLives(newLives, baseline);
    }

    /** The ban level after decay: one level less per full decay period since the last death. */
    public static int decayedLevel(EscalationSettings escalation, PlayerStats stats, long now) {
        int level = stats.banLevel();
        if (level <= 0 || escalation.decayAfterMs() <= 0 || stats.lastDeathAt() <= 0 || now <= stats.lastDeathAt()) {
            return Math.max(0, level);
        }
        long periods = (now - stats.lastDeathAt()) / escalation.decayAfterMs();
        return (int) Math.max(0, level - Math.min(periods, level));
    }

    /** The ban length for a ban at {@code level} (ignored in constant mode). */
    public static BanDuration banDuration(PaperSettings settings, RankSettings rank, int level) {
        EscalationSettings escalation = settings.escalation();
        if (escalation.ladder()) {
            List<BanDuration> ladder = rank != null && !rank.ladder().isEmpty() ? rank.ladder() : escalation.steps();
            return EscalationSettings.step(ladder, level);
        }
        return rank != null && rank.banDuration() != null ? rank.banDuration() : settings.banDuration();
    }

    /**
     * Decides what a death costs.
     *
     * @param rank     the player's rank, null for none
     * @param before   the player's data before the death ({@link PlayerStats#empty} if new)
     * @param category PLAYER, MOB, ENVIRONMENT, VOID or OTHER
     * @param cause    the damage cause recorded as the last death cause
     */
    public static Outcome decide(PaperSettings settings, RankSettings rank, PlayerStats before, String category,
                                 String cause, long now) {
        int livesBefore = settings.lives().enabled() ? lives(settings, rank, before) : -1;
        if (!settings.deathCauses().counts(category)) {
            return new Outcome(Result.CAUSE_IGNORED, before, livesBefore, null, 0);
        }
        if (inGrace(settings, before, now)) {
            return new Outcome(Result.GRACE, before, livesBefore, null, 0);
        }

        PlayerStats stats = regenerate(settings, rank, before, now);
        EscalationSettings escalation = settings.escalation();
        // Constant mode leaves the stored level alone, so switching modes back loses nothing.
        int level = escalation.ladder() ? decayedLevel(escalation, stats, now) : stats.banLevel();
        stats = stats.withBanLevel(level).withDeath(now, cause);

        LivesSettings lives = settings.lives();
        int livesLeft = -1;
        if (lives.enabled()) {
            livesLeft = Math.max(0, lives(settings, rank, stats) - 1);
            if (livesLeft > 0) {
                return new Outcome(Result.LIFE_LOST, stats.withLives(livesLeft, now), livesLeft, null, 0);
            }
        }

        int banLevel = escalation.ladder() ? Math.min(level + 1, escalation.maxLevel()) : 0;
        stats = (escalation.ladder() ? stats.withBanLevel(banLevel) : stats).withBanCounted();
        if (lives.enabled()) {
            stats = stats.withLives(livesAfterBan(lives, rank), now);
        }
        return new Outcome(Result.BANNED, stats, livesLeft, banDuration(settings, rank, banLevel), banLevel);
    }

    /** Whether the player joined less than the grace period ago. Unknown first joins never are. */
    public static boolean inGrace(PaperSettings settings, PlayerStats stats, long now) {
        return graceLeftMs(settings, stats, now) > 0;
    }

    /** Milliseconds of grace left, 0 when none. */
    public static long graceLeftMs(PaperSettings settings, PlayerStats stats, long now) {
        long grace = settings.gracePeriodMs();
        if (grace <= 0 || stats.firstJoinAt() <= 0) {
            return 0;
        }
        long end = grace == Long.MAX_VALUE || stats.firstJoinAt() > Long.MAX_VALUE - grace ? Long.MAX_VALUE
                : stats.firstJoinAt() + grace;
        return Math.max(0, end - now);
    }

    /**
     * The killer's data after a rewarded kill, or {@code killer} itself when they are already
     * at their maximum (the kill is then not rewarded).
     */
    public static PlayerStats rewardKiller(PaperSettings settings, RankSettings rank, PlayerStats killer, long now) {
        PlayerStats current = regenerate(settings, rank, killer, now);
        int max = maxLives(settings.lives(), rank);
        int lives = lives(settings, rank, current);
        if (lives >= max) {
            return killer;
        }
        return current.withLives((int) Math.min(max, (long) lives + settings.killerReward().amount()), now);
    }

    /** Lives clamped to 0..max, for admin changes. */
    public static int clampLives(PaperSettings settings, RankSettings rank, long lives) {
        return (int) Math.max(0, Math.min(maxLives(settings.lives(), rank), lives));
    }
}
