package sh.pcx.hardcoreban.common.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.HistoryEntry;
import sh.pcx.hardcoreban.common.model.KnownPlayer;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.DataSources;
import sh.pcx.hardcoreban.common.storage.SchemaNotReadyException;
import sh.pcx.hardcoreban.common.storage.StorageException;

/**
 * The single source of ban state for a server or proxy: an in-memory cache of active bans
 * and player data in front of a {@link BanStorage}.
 *
 * <h2>Threading</h2>
 * Reads ({@link #check}, {@link #activeBan}, {@link #stats} ...) and writes ({@link #ban},
 * {@link #unban}, {@link #updateStats} ...) only touch memory and may be called from any
 * thread, including the main/region thread. All database work happens on the single
 * storage thread behind the {@code executor}: {@link #maintenance()} (which the platform
 * schedules about once a second) and the queries that return futures.
 *
 * <h2>Never losing a write</h2>
 * A write changes the cache immediately and is queued as a {@link PendingOp}. The queue is
 * flushed in order; an op that fails stays queued and is retried every
 * {@code retryIntervalMs}, the cache keeps enforcing it meanwhile, and the queue is
 * journalled to disk while it is stuck so it also survives a restart.
 *
 * <h2>Failing open or closed</h2>
 * Until the cache has been loaded from the database once (and, if {@code maxStalenessMs} is
 * set, whenever the last successful read is older than that) the service does not know who
 * is banned. {@link #check} then answers {@link Access#UNAVAILABLE} when fail-closed is on,
 * and {@link Access#ALLOWED} when it is off.
 */
public final class BanService {

    /** Told about changes the caller did not make itself. Called on arbitrary threads. */
    public interface Listener {
        /** A ban ended: it expired, or another server removed it ({@code remote}). */
        default void banLifted(Ban ban, LiftType type, boolean remote) {
        }

        /** Another server issued or changed a ban. */
        default void banDiscovered(Ban ban) {
        }
    }

    public enum Access { ALLOWED, BANNED, UNAVAILABLE }

    /** @param ban the active ban when {@code access} is BANNED, else null */
    public record Verdict(Access access, Ban ban) {
    }

    /**
     * @param readOnly        never write (the proxy); expiry is then only applied in memory
     * @param refreshIntervalMs how often the cache is re-read from the database
     * @param retryIntervalMs pause between attempts while the database is failing
     * @param maxStalenessMs  0 = a loaded cache never goes stale
     */
    public record Options(boolean readOnly, long refreshIntervalMs, long retryIntervalMs,
                          long maxStalenessMs) {
    }

    public record Status(boolean connected, boolean loaded, boolean healthy, int pendingWrites,
                         int activeBans, int knownPlayers, long clockOffsetMs, long lastSyncAgeMs,
                         String lastError) {
    }

    /** How often the refresh re-reads the whole players table instead of the changed rows. */
    static final long FULL_PLAYER_RELOAD_MS = 10 * 60_000L;
    /** How far back the changed-rows read reaches past the previous read. */
    static final long PLAYER_READ_OVERLAP_MS = 60_000L;

    private final BanStorage storage;
    private final Executor executor;
    private final LongSupplier clock;
    private final PluginLog log;
    private final Options options;
    private final PendingJournal journal;

    private final ConcurrentHashMap<UUID, Ban> bans = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, PlayerStats> players = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, UUID> names = new ConcurrentHashMap<>();
    /** Guards {@link #pending} and every cache mutation that must stay consistent with it. */
    private final Object lock = new Object();
    private final Deque<PendingOp> pending = new ArrayDeque<>();

    private volatile Listener listener = new Listener() { };
    private volatile boolean failClosed;
    private volatile boolean connected;
    private volatile boolean loaded;
    private volatile boolean healthy;
    private volatile boolean closed;
    private volatile long clockOffset;
    private volatile long lastSyncAt;
    private volatile String lastError;
    // Storage-thread state.
    private long lastConnectAttemptAt = Long.MIN_VALUE / 2;
    private long lastFlushFailureAt = Long.MIN_VALUE / 2;
    private long lastRefreshAttemptAt = Long.MIN_VALUE / 2;
    private long lastFullPlayerLoadAt = Long.MIN_VALUE / 2;
    /** Storage-clock time from which the next refresh reads changed player rows. */
    private long playersSince = Long.MIN_VALUE;
    private boolean journalDirty;
    private boolean journalOnDisk;
    private String lastLoggedError;

    /**
     * @param executor serial executor of the storage thread
     * @param clock    local epoch milliseconds
     * @param journal  where stuck writes are kept across restarts; null to disable
     */
    public BanService(BanStorage storage, Executor executor, LongSupplier clock, PluginLog log,
                      Options options, boolean failClosed, PendingJournal journal) {
        this.storage = storage;
        this.executor = executor;
        this.clock = clock;
        this.log = log;
        this.options = options;
        this.failClosed = failClosed;
        this.journal = options.readOnly() ? null : journal;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setFailClosed(boolean failClosed) {
        this.failClosed = failClosed;
    }

    public boolean failClosed() {
        return failClosed;
    }

    /** Restores journalled writes into the cache and kicks off the first connection attempt. */
    public void start() {
        if (journal != null) {
            try {
                List<PendingOp> restored = journal.load();
                if (!restored.isEmpty()) {
                    synchronized (lock) {
                        for (PendingOp op : restored) {
                            pending.add(op);
                            applyToCache(op);
                        }
                        journalOnDisk = true;
                    }
                    log.warn(restored.size() + " change(s) from the last run had not reached the database; they "
                            + "were read back from " + journal.file().getFileName() + " and are written once it "
                            + "is reachable.");
                }
            } catch (IOException e) {
                // Set aside, or the next change that cannot be saved would overwrite it.
                String problem = journal.file().getFileName() + " cannot be read (" + e.getMessage() + ")";
                try {
                    Path aside = journal.setAside(clock.getAsLong());
                    log.error(problem + ". It was moved to " + aside.getFileName() + "; the changes in it are not "
                            + "replayed.", e);
                } catch (IOException moveFailed) {
                    log.error(problem + ", and it could not be moved aside (" + moveFailed.getMessage() + "); the "
                            + "changes in it are not replayed.", e);
                }
            }
        }
        wake();
    }

    // ------------------------------------------------------------------ time

    /** Epoch milliseconds on the storage clock (local clock plus the measured offset). */
    public long now() {
        return clock.getAsLong() + clockOffset;
    }

    // ------------------------------------------------------------------ reads (any thread)

    /** Decides whether {@code uuid} may enter. Never blocks. */
    public Verdict check(UUID uuid) {
        Ban ban = bans.get(uuid);
        if (ban != null && !ban.isExpired(now()) && ban.keepsOut()) {
            return new Verdict(Access.BANNED, ban);
        }
        if (failClosed && !isKnown()) {
            return new Verdict(Access.UNAVAILABLE, null);
        }
        return new Verdict(Access.ALLOWED, null);
    }

    /** Whether the cache reflects the database closely enough to trust a "not banned". */
    public boolean isKnown() {
        if (!loaded) {
            return false;
        }
        return options.maxStalenessMs() <= 0 || clock.getAsLong() - lastSyncAt <= options.maxStalenessMs();
    }

    /** The player's ban if it has not expired (either mode). */
    public Optional<Ban> activeBan(UUID uuid) {
        Ban ban = bans.get(uuid);
        return ban != null && !ban.isExpired(now()) ? Optional.of(ban) : Optional.empty();
    }

    public Optional<Ban> activeBan(String name) {
        UUID uuid = names.get(name.toLowerCase(Locale.ROOT));
        if (uuid != null) {
            Optional<Ban> ban = activeBan(uuid);
            if (ban.isPresent()) {
                return ban;
            }
        }
        long now = now();
        for (Ban ban : bans.values()) {
            if (ban.name().equalsIgnoreCase(name) && !ban.isExpired(now)) {
                return Optional.of(ban);
            }
        }
        return Optional.empty();
    }

    /** Unexpired bans, soonest expiry first, permanent last. */
    public List<Ban> activeBans() {
        long now = now();
        List<Ban> out = new ArrayList<>();
        for (Ban ban : bans.values()) {
            if (!ban.isExpired(now)) {
                out.add(ban);
            }
        }
        out.sort(Comparator.comparingLong(Ban::expiresAt).thenComparing(Ban::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    public Optional<PlayerStats> stats(UUID uuid) {
        return Optional.ofNullable(players.get(uuid));
    }

    public Collection<PlayerStats> allStats() {
        return players.values();
    }

    /**
     * Names the cache knows that start with {@code prefix} (case-insensitive), sorted, at most
     * {@code limit}; for tab completion. Never blocks.
     */
    public List<String> namesStartingWith(String prefix, int limit) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, UUID> entry : names.entrySet()) {
            if (entry.getKey().startsWith(lower)) {
                UUID uuid = entry.getValue();
                Ban ban = bans.get(uuid);
                PlayerStats stats = players.get(uuid);
                String display = ban != null && ban.name().equalsIgnoreCase(entry.getKey()) ? ban.name()
                        : stats != null && stats.name() != null && stats.name().equalsIgnoreCase(entry.getKey())
                        ? stats.name() : entry.getKey();
                out.add(display);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out.size() > limit ? List.copyOf(out.subList(0, Math.max(0, limit))) : out;
    }

    /** A player the cache knows by name (banned now, or with player data). Never blocks. */
    public Optional<KnownPlayer> knownPlayer(String name) {
        UUID uuid = names.get(name.toLowerCase(Locale.ROOT));
        if (uuid == null) {
            return Optional.empty();
        }
        Ban ban = bans.get(uuid);
        PlayerStats stats = players.get(uuid);
        return Optional.of(new KnownPlayer(uuid, ban != null ? ban.name() : stats != null ? stats.name() : name));
    }

    // ------------------------------------------------------------------ writes (any thread)

    /** Makes {@code ban} the player's active ban. Returns the ban it replaced, if any. */
    public Optional<Ban> ban(Ban ban) {
        requireWritable();
        Ban previous;
        synchronized (lock) {
            previous = bans.put(ban.uuid(), ban);
            index(ban.uuid(), ban.name());
            enqueue(new PendingOp.InsertBan(ban));
        }
        wake();
        return Optional.ofNullable(previous);
    }

    /**
     * Ends the player's ban. Returns the ban that was lifted, empty if there was none.
     *
     * <p>A ban that has already run out but not been swept yet (the up-to-a-second gap before
     * {@link #maintenance()} gets to it) is left for the sweep, which records it as expired and
     * reports it to the {@link Listener} exactly once. Removing it here would swallow that
     * report: no unban event, no expiry webhook, no restore of an online spectator.
     */
    public Optional<Ban> unban(UUID uuid, LiftType type, String liftedBy, String reason) {
        requireWritable();
        Ban ban;
        synchronized (lock) {
            ban = bans.get(uuid);
            if (ban == null) {
                return Optional.empty();
            }
            long now = now();
            if (ban.isExpired(now)) {
                ban = null;
            } else {
                bans.remove(uuid, ban);
                enqueue(new PendingOp.LiftBan(ban, type, now, liftedBy, reason));
            }
        }
        // Either flushes the lift or sweeps the expired ban right away.
        wake();
        return Optional.ofNullable(ban);
    }

    /** Moves the end of the player's active ban. Returns the changed ban. */
    public Optional<Ban> setExpiry(UUID uuid, long newExpiresAt) {
        requireWritable();
        Ban changed;
        synchronized (lock) {
            Ban ban = bans.get(uuid);
            if (ban == null || ban.isExpired(now())) {
                return Optional.empty();
            }
            changed = ban.withExpiry(newExpiresAt);
            bans.put(uuid, changed);
            enqueue(new PendingOp.UpdateExpiry(ban, newExpiresAt));
        }
        wake();
        return Optional.of(changed);
    }

    /**
     * Atomically replaces a player's data. {@code change} receives the current value (an empty
     * one for a new player) and may return the same instance to change nothing.
     */
    public PlayerStats updateStats(UUID uuid, String name, UnaryOperator<PlayerStats> change) {
        requireWritable();
        PlayerStats result;
        synchronized (lock) {
            PlayerStats current = players.get(uuid);
            PlayerStats original = current != null ? current : PlayerStats.empty(uuid, name);
            PlayerStats base = original;
            if (name != null && !name.equals(base.name())) {
                base = base.withName(name);
            }
            result = change.apply(base);
            if (result.equals(current)) {
                return result;
            }
            players.put(uuid, result);
            index(uuid, result.name());
            // Only what this change touched is written, so another server's change to another
            // field of the same player, not yet read into this cache, is not overwritten.
            enqueue(new PendingOp.SavePlayer(result, result.changesFrom(original)));
        }
        wake();
        return result;
    }

    public void recordDeath(DeathRecord death) {
        requireWritable();
        synchronized (lock) {
            enqueue(new PendingOp.InsertDeath(death));
        }
        wake();
    }

    // ------------------------------------------------------------------ async queries

    /**
     * Reads the ban list from the database now rather than at the next refresh, so a ban
     * another server made moments ago is in the cache when the future completes. For a command
     * that would otherwise answer from a cache that has not seen it yet ({@code /hcb unban} on a
     * shared database). Runs on the storage thread; fails when the database is not connected,
     * and leaves the cache as it was when the read fails (logged as any refresh is).
     */
    public CompletableFuture<Void> refreshNow() {
        return query(() -> {
            if (loaded) {
                lastRefreshAttemptAt = clock.getAsLong();
                refresh();
            }
            return null;
        });
    }

    public CompletableFuture<List<HistoryEntry>> history(UUID uuid, int limit) {
        return query(() -> storage.history(uuid, limit));
    }

    /** Looks a name up in the cache, then in the database (players and ban history). */
    public CompletableFuture<Optional<KnownPlayer>> findPlayer(String name) {
        Optional<KnownPlayer> cached = knownPlayer(name);
        if (cached.isPresent()) {
            return CompletableFuture.completedFuture(cached);
        }
        return query(() -> storage.findPlayerByName(name));
    }

    /** The player's counted deaths, newest first. */
    public CompletableFuture<List<DeathRecord>> deaths(UUID uuid, int limit) {
        return query(() -> storage.deaths(uuid, limit));
    }

    /**
     * When {@code killer} last gained a life for killing {@code victim}, 0 if never. Deaths
     * still queued for writing are taken into account.
     */
    public CompletableFuture<Long> lastKillerReward(UUID killer, UUID victim) {
        long queued = 0;
        synchronized (lock) {
            for (PendingOp op : pending) {
                if (op instanceof PendingOp.InsertDeath insert && insert.death().killerRewarded()
                        && killer.equals(insert.death().killerUuid()) && victim.equals(insert.death().uuid())) {
                    queued = Math.max(queued, insert.death().diedAt());
                }
            }
        }
        long fromQueue = queued;
        return query(() -> Math.max(fromQueue, storage.lastKillerReward(killer, victim)));
    }

    private interface Query<T> {
        T run() throws StorageException;
    }

    private <T> CompletableFuture<T> query(Query<T> query) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    if (!connected) {
                        throw new StorageException("the database is not connected"
                                + (lastError == null ? "" : " (" + lastError + ")"));
                    }
                    future.complete(query.run());
                } catch (StorageException | RuntimeException e) {
                    future.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) {
            future.completeExceptionally(new StorageException("the plugin is shutting down"));
        }
        return future;
    }

    // ------------------------------------------------------------------ storage thread

    /**
     * One round of housekeeping: (re)connect, flush queued writes, refresh the cache, expire
     * bans. Cheap when there is nothing to do. Must run on the storage thread.
     */
    public void maintenance() {
        if (closed) {
            return;
        }
        try {
            long local = clock.getAsLong();
            if (!connected && local - lastConnectAttemptAt >= options.retryIntervalMs()) {
                lastConnectAttemptAt = local;
                connect();
            }
            if (connected) {
                if (hasPending() && local - lastFlushFailureAt >= options.retryIntervalMs()) {
                    flush();
                }
                boolean due = !loaded
                        ? local - lastRefreshAttemptAt >= options.retryIntervalMs()
                        : local - lastRefreshAttemptAt >= options.refreshIntervalMs();
                if (due) {
                    lastRefreshAttemptAt = local;
                    refresh();
                }
            }
            sweepExpired();
            syncJournal();
        } catch (RuntimeException e) {
            log.error("Unexpected error in ban maintenance", e);
        }
    }

    private void connect() {
        try {
            storage.init();
            connected = true;
            if (lastLoggedError != null) {
                log.info("Connected to the ban database.");
            }
            succeeded();
        } catch (SchemaNotReadyException e) {
            failed("The ban database is not ready: " + e.getMessage(), e);
        } catch (StorageException e) {
            failed(e.getMessage(), e);
        }
    }

    private void flush() {
        while (true) {
            PendingOp op;
            synchronized (lock) {
                op = pending.peek();
            }
            if (op == null) {
                lastFlushFailureAt = Long.MIN_VALUE / 2;
                return;
            }
            try {
                op.apply(storage);
            } catch (StorageException e) {
                lastFlushFailureAt = clock.getAsLong();
                int size;
                synchronized (lock) {
                    size = pending.size();
                    journalDirty = true;
                }
                failed("Could not save the " + op.describe() + " (" + size + " change(s) queued, still enforced "
                        + "from memory, retrying): " + e.getMessage(), e);
                return;
            }
            synchronized (lock) {
                pending.poll();
                if (journalOnDisk) {
                    journalDirty = true;
                }
            }
            succeeded();
        }
    }

    private void refresh() {
        List<Ban> activeRows;
        List<PlayerStats> playerRows;
        long offset;
        long local = clock.getAsLong();
        // Player rows: the whole table on the first load and every FULL_PLAYER_RELOAD_MS (rows
        // deleted by hand); in between only the rows saved since the last read, with an overlap
        // for saves that committed late.
        boolean fullPlayers = !loaded || local - lastFullPlayerLoadAt >= FULL_PLAYER_RELOAD_MS;
        long storageNow;
        try {
            storageNow = storage.currentTimeMillis();
            offset = storageNow - local;
            activeRows = storage.loadActiveBans();
            playerRows = fullPlayers ? storage.loadPlayers() : storage.loadPlayersUpdatedSince(playersSince);
        } catch (StorageException e) {
            failed("Could not read bans from the database: " + e.getMessage(), e);
            return;
        }
        playersSince = storageNow - PLAYER_READ_OVERLAP_MS;
        if (fullPlayers) {
            lastFullPlayerLoadAt = local;
        }
        // Ignore sub-second jitter so "now" does not wobble with network latency.
        clockOffset = Math.abs(offset) < 1000 ? 0 : offset;
        long now = now();

        List<Ban> lifted = new ArrayList<>();
        List<Ban> expiredElsewhere = new ArrayList<>();
        List<Ban> discovered = new ArrayList<>();
        boolean first = !loaded;
        synchronized (lock) {
            Map<UUID, Ban> snapshot = new HashMap<>();
            for (Ban ban : activeRows) {
                // A read-only client cannot sweep the table; skip what has already run out so
                // it is not re-added and re-expired on every refresh.
                if (!(options.readOnly() && ban.isExpired(now))) {
                    snapshot.put(ban.uuid(), ban);
                }
            }
            Map<UUID, PlayerStats> statsSnapshot = new HashMap<>();
            for (PlayerStats stats : playerRows) {
                statsSnapshot.put(stats.uuid(), stats);
            }
            // Writes still queued are newer than what the database returned.
            for (PendingOp op : pending) {
                switch (op) {
                    case PendingOp.InsertBan insert -> snapshot.put(insert.ban().uuid(), insert.ban());
                    case PendingOp.LiftBan lift -> snapshot.remove(lift.ban().uuid(), lift.ban());
                    case PendingOp.UpdateExpiry update -> snapshot.computeIfPresent(update.ban().uuid(),
                            (uuid, ban) -> ban.createdAt() == update.ban().createdAt()
                                    ? ban.withExpiry(update.newExpiresAt()) : ban);
                    case PendingOp.SavePlayer save -> statsSnapshot.compute(save.stats().uuid(),
                            (uuid, row) -> row == null ? save.stats() : row.withFields(save.stats(), save.changed()));
                    case PendingOp.InsertDeath ignored -> { }
                }
            }
            for (Ban cached : List.copyOf(bans.values())) {
                Ban fresh = snapshot.get(cached.uuid());
                if (fresh == null && bans.remove(cached.uuid(), cached)) {
                    if (cached.isExpired(now)) {
                        // Another server swept it before this one did: still report the expiry
                        // here (as remote, so the webhook is only posted by the sweeping server).
                        expiredElsewhere.add(cached);
                    } else {
                        lifted.add(cached);
                    }
                }
            }
            for (Ban fresh : snapshot.values()) {
                Ban cached = bans.get(fresh.uuid());
                if (cached == null || cached.createdAt() != fresh.createdAt()
                        || cached.expiresAt() != fresh.expiresAt() || cached.mode() != fresh.mode()) {
                    // Keep death details we already hold; the active table does not store them.
                    Ban merged = cached != null && cached.createdAt() == fresh.createdAt() && cached.death() != null
                            ? new Ban(fresh.uuid(), fresh.name(), fresh.createdAt(), fresh.expiresAt(),
                            fresh.source(), fresh.mode(), fresh.banLevel(), fresh.reason(), fresh.bannedBy(),
                            cached.death())
                            : fresh;
                    bans.put(fresh.uuid(), merged);
                    if (!first && !fresh.isExpired(now)) {
                        discovered.add(merged);
                    }
                }
                index(fresh.uuid(), fresh.name());
            }
            if (fullPlayers) {
                players.keySet().retainAll(statsSnapshot.keySet());
            }
            players.putAll(statsSnapshot);
            for (PlayerStats stats : statsSnapshot.values()) {
                index(stats.uuid(), stats.name());
            }
        }
        lastSyncAt = clock.getAsLong();
        if (first) {
            loaded = true;
            log.info("Loaded " + bans.size() + " active ban(s) and " + players.size() + " player record(s).");
        }
        succeeded();

        Listener target = listener;
        for (Ban ban : lifted) {
            target.banLifted(ban, LiftType.OTHER, true);
        }
        for (Ban ban : expiredElsewhere) {
            target.banLifted(ban, LiftType.EXPIRED, true);
        }
        for (Ban ban : discovered) {
            target.banDiscovered(ban);
        }
    }

    private void sweepExpired() {
        if (bans.isEmpty()) {
            return;
        }
        long now = now();
        List<Ban> expired = new ArrayList<>();
        synchronized (lock) {
            for (Ban ban : bans.values()) {
                if (ban.isExpired(now) && bans.remove(ban.uuid(), ban)) {
                    expired.add(ban);
                    if (!options.readOnly()) {
                        enqueue(new PendingOp.LiftBan(ban, LiftType.EXPIRED, ban.expiresAt(), null, null));
                    }
                }
            }
        }
        if (expired.isEmpty()) {
            return;
        }
        Listener target = listener;
        for (Ban ban : expired) {
            target.banLifted(ban, LiftType.EXPIRED, false);
        }
        if (connected && !options.readOnly()) {
            flush();
        }
    }

    private void syncJournal() {
        if (journal == null) {
            return;
        }
        List<PendingOp> copy;
        synchronized (lock) {
            if (!journalDirty) {
                return;
            }
            journalDirty = false;
            copy = List.copyOf(pending);
        }
        try {
            journal.save(copy);
            journalOnDisk = !copy.isEmpty();
        } catch (IOException e) {
            log.error("Could not write the pending-writes journal", e);
        }
    }

    /**
     * Final flush on shutdown; call after the storage thread has stopped. Whatever cannot be
     * written is left in the journal for the next start.
     */
    public void close() {
        closed = true;
        if (!options.readOnly()) {
            if (connected && hasPending()) {
                flush();
            }
            synchronized (lock) {
                journalDirty = !pending.isEmpty() || journalOnDisk;
                if (!pending.isEmpty()) {
                    log.warn(pending.size() + " change(s) could not be written to the database; they were "
                            + "saved to disk and will be retried on the next start.");
                }
            }
            syncJournal();
        }
        storage.close();
    }

    public Status status() {
        int queued;
        synchronized (lock) {
            queued = pending.size();
        }
        return new Status(connected, loaded, healthy, queued, activeBans().size(), players.size(), clockOffset,
                loaded ? clock.getAsLong() - lastSyncAt : -1, lastError);
    }

    // ------------------------------------------------------------------ helpers

    /** Asks the storage thread for a maintenance round soon; a no-op once it has stopped. */
    private void wake() {
        try {
            executor.execute(this::maintenance);
        } catch (RejectedExecutionException e) {
            // Shutting down: close() flushes or journals whatever is queued.
        }
    }

    private boolean hasPending() {
        synchronized (lock) {
            return !pending.isEmpty();
        }
    }

    /** Caller holds {@link #lock}. */
    private void enqueue(PendingOp op) {
        pending.add(op);
        if (journalOnDisk) {
            journalDirty = true;
        }
    }

    /** Replays a journalled op onto the cache. Caller holds {@link #lock}. */
    private void applyToCache(PendingOp op) {
        switch (op) {
            case PendingOp.InsertBan insert -> {
                bans.put(insert.ban().uuid(), insert.ban());
                index(insert.ban().uuid(), insert.ban().name());
            }
            case PendingOp.LiftBan lift -> bans.remove(lift.ban().uuid(), lift.ban());
            case PendingOp.UpdateExpiry update -> bans.computeIfPresent(update.ban().uuid(),
                    (uuid, ban) -> ban.withExpiry(update.newExpiresAt()));
            case PendingOp.SavePlayer save -> {
                players.put(save.stats().uuid(), save.stats());
                index(save.stats().uuid(), save.stats().name());
            }
            case PendingOp.InsertDeath ignored -> { }
        }
    }

    private void index(UUID uuid, String name) {
        if (name != null && !name.isEmpty()) {
            names.put(name.toLowerCase(Locale.ROOT), uuid);
        }
    }

    private void requireWritable() {
        if (options.readOnly()) {
            throw new IllegalStateException("this ban service is read-only");
        }
    }

    private void succeeded() {
        healthy = true;
        lastError = null;
        if (lastLoggedError != null) {
            lastLoggedError = null;
            log.info("The ban database is reachable again.");
        }
    }

    /** Logs a failure once; repeats of the same message only go to debug. */
    private void failed(String message, Throwable error) {
        healthy = false;
        lastError = message;
        if (!message.equals(lastLoggedError)) {
            lastLoggedError = message;
            log.warn((isKnown() ? message : DataSources.sentence(message)) + (isKnown() ? "" : failClosed
                    ? " The ban list is unknown, so access is DENIED until this is fixed (fail-closed: true)."
                    : " The ban list is unknown and access is ALLOWED meanwhile (fail-closed: false)."));
            log.debug(String.valueOf(error));
        } else {
            log.debug(message);
        }
    }
}
