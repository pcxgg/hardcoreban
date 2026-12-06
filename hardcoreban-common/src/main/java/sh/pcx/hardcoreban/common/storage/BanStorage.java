package sh.pcx.hardcoreban.common.storage;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.KnownPlayer;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;

/**
 * Blocking persistence for bans. Every method may do I/O and must only be called from the
 * storage thread owned by {@code BanService}; game threads read the in-memory cache instead.
 */
public interface BanStorage extends AutoCloseable {

    /**
     * Opens the connection (pool) and makes the schema current. Safe to call again after a
     * failure. Read-only implementations verify the schema instead of migrating it.
     */
    void init() throws StorageException;

    /**
     * The storage clock in epoch milliseconds: the database server's clock for a shared
     * database, the local clock for a local file. Expiry is computed and compared on this
     * clock so that the hosts' own clocks do not have to agree.
     */
    long currentTimeMillis() throws StorageException;

    /** Every row of the active table, including bans that have expired but were not swept yet. */
    List<Ban> loadActiveBans() throws StorageException;

    /**
     * Records a new ban: appends it to the history, closes any still-open history entry of the
     * same player as {@link LiftType#REPLACED} and makes it the player's active ban.
     * Idempotent for the same {@code (uuid, createdAt)}.
     */
    void insertBan(Ban ban) throws StorageException;

    /**
     * Ends {@code ban}: stamps its history entry and removes it from the active table. Only
     * touches rows belonging to exactly this ban (same {@code createdAt}), so lifting an old
     * ban can never remove a newer one. Idempotent.
     */
    void liftBan(Ban ban, LiftType type, long liftedAt, String liftedBy, String reason)
            throws StorageException;

    /** Newest first. */
    List<HistoryEntry> history(UUID uuid, int limit) throws StorageException;

    /** Case-insensitive lookup of the most recent player with that name in the history. */
    Optional<KnownPlayer> findPlayerByName(String name) throws StorageException;

    /** Changes the expiry of exactly this active ban and of its open history entry. Idempotent. */
    void updateExpiry(Ban ban, long newExpiresAt) throws StorageException;

    /** Every row of the players table (lives, ban level, counters). */
    List<PlayerStats> loadPlayers() throws StorageException;

    /**
     * The rows of the players table saved at or after {@code since} (storage clock, see
     * {@link #currentTimeMillis()}); for the periodic refresh, which would otherwise re-read
     * the whole table. Implementations without a change time may return every row.
     */
    default List<PlayerStats> loadPlayersUpdatedSince(long since) throws StorageException {
        return loadPlayers();
    }

    /**
     * Writes the {@code changed} fields of one player's row and leaves the others as they are in
     * the database, so a change made on another server to another field is kept. A player
     * without a row gets the whole of {@code stats}. Idempotent.
     */
    void savePlayer(PlayerStats stats, Set<PlayerStats.Field> changed) throws StorageException;

    /** Writes every field of one player's row. */
    default void savePlayer(PlayerStats stats) throws StorageException {
        savePlayer(stats, EnumSet.allOf(PlayerStats.Field.class));
    }

    /** Appends one death. Idempotent for the same {@code (uuid, diedAt)}. */
    void insertDeath(DeathRecord death) throws StorageException;

    /** The player's counted deaths, newest first. */
    List<DeathRecord> deaths(UUID uuid, int limit) throws StorageException;

    /**
     * When {@code killer} last gained a life for killing {@code victim}, 0 if never; for the
     * killer-reward cooldown.
     */
    long lastKillerReward(UUID killer, UUID victim) throws StorageException;

    @Override
    void close();
}
