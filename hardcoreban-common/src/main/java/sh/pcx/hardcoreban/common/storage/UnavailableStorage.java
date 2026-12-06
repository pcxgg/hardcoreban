package sh.pcx.hardcoreban.common.storage;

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
 * Stands in for the database when it is not known which one to use (config.yml could not be
 * read and there is no earlier configuration). Every operation fails with {@code reason}, so
 * the ban list is never loaded and a fail-closed service refuses every login; writes stay
 * queued (and journalled) for the real database after the next start.
 */
public final class UnavailableStorage implements BanStorage {

    private final String reason;

    public UnavailableStorage(String reason) {
        this.reason = reason;
    }

    private StorageException failure() {
        return new StorageException(reason);
    }

    @Override
    public void init() throws StorageException {
        throw failure();
    }

    @Override
    public long currentTimeMillis() throws StorageException {
        throw failure();
    }

    @Override
    public List<Ban> loadActiveBans() throws StorageException {
        throw failure();
    }

    @Override
    public void insertBan(Ban ban) throws StorageException {
        throw failure();
    }

    @Override
    public void liftBan(Ban ban, LiftType type, long liftedAt, String liftedBy, String reason)
            throws StorageException {
        throw failure();
    }

    @Override
    public List<HistoryEntry> history(UUID uuid, int limit) throws StorageException {
        throw failure();
    }

    @Override
    public Optional<KnownPlayer> findPlayerByName(String name) throws StorageException {
        throw failure();
    }

    @Override
    public void updateExpiry(Ban ban, long newExpiresAt) throws StorageException {
        throw failure();
    }

    @Override
    public List<PlayerStats> loadPlayers() throws StorageException {
        throw failure();
    }

    @Override
    public void savePlayer(PlayerStats stats, Set<PlayerStats.Field> changed) throws StorageException {
        throw failure();
    }

    @Override
    public void insertDeath(DeathRecord death) throws StorageException {
        throw failure();
    }

    @Override
    public List<DeathRecord> deaths(UUID uuid, int limit) throws StorageException {
        throw failure();
    }

    @Override
    public long lastKillerReward(UUID killer, UUID victim) throws StorageException {
        throw failure();
    }

    @Override
    public void close() {
    }
}
