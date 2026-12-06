package sh.pcx.hardcoreban.common.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.KnownPlayer;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.StorageException;

/** In-memory {@link BanStorage} whose every call can be made to fail. Records the calls made. */
final class FakeStorage implements BanStorage {

    final Map<UUID, Ban> active = new LinkedHashMap<>();
    final Map<UUID, PlayerStats> players = new LinkedHashMap<>();
    /** Storage-clock save time of each player row. */
    final Map<UUID, Long> updatedAt = new LinkedHashMap<>();
    final List<DeathRecord> deaths = new ArrayList<>();
    final List<String> lifts = new ArrayList<>();
    final List<String> calls = new ArrayList<>();
    volatile boolean down;
    /** Reads work, writes fail. */
    volatile boolean writesDown;
    long clockSkewMs;
    private final LongSupplier localClock;

    FakeStorage(LongSupplier localClock) {
        this.localClock = localClock;
    }

    private void touch(String call) throws StorageException {
        calls.add(call);
        if (down) {
            throw new StorageException("database is down");
        }
    }

    private void write(String call) throws StorageException {
        touch(call);
        if (writesDown) {
            throw new StorageException("writes are failing");
        }
    }

    @Override
    public void init() throws StorageException {
        touch("init");
    }

    @Override
    public long currentTimeMillis() throws StorageException {
        touch("clock");
        return localClock.getAsLong() + clockSkewMs;
    }

    @Override
    public synchronized List<Ban> loadActiveBans() throws StorageException {
        touch("loadActiveBans");
        return new ArrayList<>(active.values());
    }

    @Override
    public synchronized void insertBan(Ban ban) throws StorageException {
        write("insertBan " + ban.name());
        active.put(ban.uuid(), ban);
    }

    @Override
    public synchronized void liftBan(Ban ban, LiftType type, long liftedAt, String liftedBy, String reason)
            throws StorageException {
        write("liftBan " + ban.name());
        Ban current = active.get(ban.uuid());
        if (current != null && current.createdAt() == ban.createdAt()) {
            active.remove(ban.uuid());
        }
        lifts.add(ban.name() + ":" + type + ":" + liftedBy);
    }

    @Override
    public List<HistoryEntry> history(UUID uuid, int limit) throws StorageException {
        touch("history");
        return List.of();
    }

    @Override
    public Optional<KnownPlayer> findPlayerByName(String name) throws StorageException {
        touch("findPlayerByName " + name);
        return Optional.empty();
    }

    @Override
    public synchronized void updateExpiry(Ban ban, long newExpiresAt) throws StorageException {
        write("updateExpiry " + ban.name());
        Ban current = active.get(ban.uuid());
        if (current != null && current.createdAt() == ban.createdAt()) {
            active.put(ban.uuid(), current.withExpiry(newExpiresAt));
        }
    }

    @Override
    public synchronized List<PlayerStats> loadPlayers() throws StorageException {
        touch("loadPlayers");
        return new ArrayList<>(players.values());
    }

    @Override
    public synchronized List<PlayerStats> loadPlayersUpdatedSince(long since) throws StorageException {
        touch("loadPlayersUpdatedSince");
        return players.values().stream().filter(p -> updatedAt.getOrDefault(p.uuid(), 0L) >= since).toList();
    }

    @Override
    public synchronized void savePlayer(PlayerStats stats, Set<PlayerStats.Field> changed) throws StorageException {
        write("savePlayer " + stats.name());
        PlayerStats row = players.get(stats.uuid());
        players.put(stats.uuid(), row == null ? stats : row.withFields(stats, changed));
        updatedAt.put(stats.uuid(), localClock.getAsLong() + clockSkewMs);
    }

    /** A row written by another server at the current storage time. */
    synchronized void putPlayerFromElsewhere(PlayerStats stats) {
        players.put(stats.uuid(), stats);
        updatedAt.put(stats.uuid(), localClock.getAsLong() + clockSkewMs);
    }

    @Override
    public synchronized void insertDeath(DeathRecord death) throws StorageException {
        write("insertDeath " + death.name());
        deaths.add(death);
    }

    @Override
    public synchronized List<DeathRecord> deaths(UUID uuid, int limit) throws StorageException {
        touch("deaths");
        return deaths.stream().filter(d -> d.uuid().equals(uuid)).limit(limit).toList();
    }

    @Override
    public synchronized long lastKillerReward(UUID killer, UUID victim) throws StorageException {
        touch("lastKillerReward");
        return deaths.stream().filter(d -> d.killerRewarded() && killer.equals(d.killerUuid())
                && victim.equals(d.uuid())).mapToLong(DeathRecord::diedAt).max().orElse(0);
    }

    @Override
    public void close() {
        calls.add("close");
    }
}
