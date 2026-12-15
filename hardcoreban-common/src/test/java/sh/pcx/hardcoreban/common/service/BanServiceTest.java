package sh.pcx.hardcoreban.common.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.service.BanService.Access;

class BanServiceTest {

    static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    static final long RETRY = 10_000;
    static final long REFRESH = 30_000;

    final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
    final FakeStorage storage = new FakeStorage(clock::get);
    /** Stands in for the storage thread: tasks run only when the test drains it. */
    final Deque<Runnable> tasks = new ArrayDeque<>();
    final Executor executor = tasks::add;
    final List<String> events = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();

    @TempDir
    Path dir;

    final PluginLog log = new PluginLog() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
            warnings.add(message);
        }

        @Override
        public void error(String message, Throwable error) {
            warnings.add(message);
        }

        @Override
        public void debug(String message) {
        }
    };

    BanService service(boolean readOnly, boolean failClosed, long maxStaleness) {
        BanService service = new BanService(storage, executor, clock::get, log,
                new BanService.Options(readOnly, REFRESH, RETRY, maxStaleness), failClosed,
                new PendingJournal(dir.resolve("pending.bin")));
        service.setListener(new BanService.Listener() {
            @Override
            public void banLifted(Ban ban, LiftType type, boolean remote) {
                events.add("lifted " + ban.name() + " " + type + (remote ? " remote" : ""));
            }

            @Override
            public void banDiscovered(Ban ban) {
                events.add("discovered " + ban.name());
            }
        });
        return service;
    }

    BanService started() {
        BanService service = service(false, true, 0);
        service.start();
        drain();
        return service;
    }

    void drain() {
        while (!tasks.isEmpty()) {
            tasks.poll().run();
        }
    }

    void advance(long ms) {
        clock.addAndGet(ms);
    }

    Ban ban(UUID uuid, String name, long lengthMs) {
        long now = clock.get();
        return Ban.simple(uuid, name, now, now + lengthMs, BanSource.DEATH, "Died", "death");
    }

    // ------------------------------------------------------------------ fail open / closed

    @Test
    void failsClosedUntilTheBanListHasBeenRead() {
        storage.down = true;
        BanService service = service(false, true, 0);
        service.start();
        drain();
        assertEquals(Access.UNAVAILABLE, service.check(ALICE).access());
        assertFalse(service.isKnown());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("DENIED"), warnings.get(0));
        // The driver's text has no full stop of its own: one is added before the next sentence.
        assertTrue(warnings.get(0).startsWith("database is down. The ban list is unknown"), warnings.get(0));

        service.setFailClosed(false);
        assertEquals(Access.ALLOWED, service.check(ALICE).access());
        service.setFailClosed(true);

        storage.down = false;
        service.maintenance(); // retry interval not over yet
        assertFalse(service.isKnown());
        advance(RETRY);
        service.maintenance();
        assertTrue(service.isKnown());
        assertEquals(Access.ALLOWED, service.check(ALICE).access());
    }

    @Test
    void failOpenLogsThatAccessIsAllowed() {
        storage.down = true;
        BanService service = service(false, false, 0);
        service.start();
        drain();
        assertEquals(Access.ALLOWED, service.check(ALICE).access());
        assertTrue(warnings.get(0).contains("ALLOWED"), warnings.get(0));
    }

    @Test
    void aStaleCacheCountsAsUnknownWhenStalenessIsLimited() {
        BanService service = service(true, true, 60_000);
        service.start();
        drain();
        assertEquals(Access.ALLOWED, service.check(ALICE).access());
        storage.down = true;
        advance(61_000);
        service.maintenance();
        assertEquals(Access.UNAVAILABLE, service.check(ALICE).access());
    }

    // ------------------------------------------------------------------ never losing a ban

    // Cached at once, written in the background, kept across a restart while the database is
    // down, retried after the retry interval: the test kit's contract, in BanWriteContractTest
    // and PlayerWriteContractTest.

    /**
     * A journal that cannot be read is moved aside: the next change that cannot be saved would
     * otherwise overwrite it with the new queue.
     */
    @Test
    void anUnreadableJournalIsSetAsideAndNotOverwritten() throws Exception {
        Files.writeString(dir.resolve("pending.bin"), "not a journal");
        BanService service = started();
        assertTrue(warnings.stream().anyMatch(w -> w.startsWith("pending.bin cannot be read")), warnings.toString());

        storage.down = true;
        service.ban(ban(ALICE, "Alice", 3_600_000));
        drain();
        service.close();

        assertEquals(List.of("not a journal"), Files.list(dir)
                .filter(file -> file.getFileName().toString().startsWith("pending.bin.unreadable-"))
                .map(file -> {
                    try {
                        return Files.readString(file);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }).toList());
        assertTrue(Files.exists(dir.resolve("pending.bin")), "the new queue has a journal of its own");
    }

    @Test
    void queuedWritesWinOverWhatTheDatabaseStillSays() {
        BanService service = started();
        storage.writesDown = true;
        service.ban(ban(ALICE, "Alice", 3_600_000));
        drain();
        advance(REFRESH);
        service.maintenance(); // refresh reads a database without the ban
        assertEquals(Access.BANNED, service.check(ALICE).access());
        assertTrue(events.isEmpty(), events.toString());
    }

    /**
     * A queued player save only covers the fields it changed: a refresh keeps another server's
     * newer value of the other fields, and so does the save once it reaches the database.
     */
    @Test
    void aQueuedPlayerSaveKeepsAnotherServersChangeToOtherFields() {
        storage.putPlayerFromElsewhere(PlayerStats.empty(ALICE, "Alice"));
        BanService service = started();
        storage.writesDown = true;
        service.updateStats(ALICE, "Alice", stats -> stats.withBossBar(Boolean.FALSE));
        drain();
        storage.putPlayerFromElsewhere(PlayerStats.empty(ALICE, "Alice").withLives(1, clock.get()));

        advance(REFRESH);
        service.maintenance();
        assertEquals(PlayerStats.empty(ALICE, "Alice").withLives(1, clock.get() - REFRESH)
                .withBossBar(Boolean.FALSE), service.stats(ALICE).orElseThrow());

        storage.writesDown = false;
        advance(RETRY);
        service.maintenance();
        assertEquals(0, service.status().pendingWrites());
        assertEquals(PlayerStats.empty(ALICE, "Alice").withLives(1, clock.get() - REFRESH - RETRY)
                .withBossBar(Boolean.FALSE), storage.players.get(ALICE));
    }

    @Test
    void expiredBansAreLiftedAndReported() {
        BanService service = started();
        service.ban(ban(ALICE, "Alice", 10_000));
        drain();
        advance(9_999);
        service.maintenance();
        assertEquals(Access.BANNED, service.check(ALICE).access());
        advance(1);
        assertEquals(Access.ALLOWED, service.check(ALICE).access(), "expired bans stop applying at once");
        service.maintenance();
        assertEquals(List.of("lifted Alice EXPIRED"), events);
        assertEquals(List.of("Alice:EXPIRED:null"), storage.lifts);
        assertFalse(storage.active.containsKey(ALICE));
    }

    @Test
    void unbanningAnExpiredBanRecordsItAsExpired() {
        BanService service = started();
        service.ban(ban(ALICE, "Alice", 10_000));
        drain();
        advance(20_000);
        assertTrue(service.unban(ALICE, LiftType.PARDONED, "Admin", null).isEmpty());
        drain();
        assertEquals(List.of("Alice:EXPIRED:null"), storage.lifts);
        assertEquals(List.of("lifted Alice EXPIRED"), events);
    }

    /**
     * A pardon in the gap between a ban running out and the sweep must not swallow the expiry:
     * the listener (unban event, expiry webhook, spectator restore) hears about it exactly once.
     */
    @Test
    void anUnbanInTheExpiryGapStillReportsTheExpiryOnce() {
        BanService service = started();
        service.ban(ban(ALICE, "Alice", 10_000));
        drain();
        advance(10_000);
        assertTrue(service.unban(ALICE, LiftType.PARDONED, "Admin", null).isEmpty());
        assertTrue(service.unban(ALICE, LiftType.REVIVED, "Bob", null).isEmpty());
        assertTrue(service.setExpiry(ALICE, clock.get() + 60_000).isEmpty(), "an expired ban cannot be extended");
        drain();
        service.maintenance();
        advance(REFRESH);
        service.maintenance();
        assertEquals(List.of("lifted Alice EXPIRED"), events);
        assertEquals(List.of("Alice:EXPIRED:null"), storage.lifts);
        assertEquals(Access.ALLOWED, service.check(ALICE).access());
    }

    /** Another server swept an expired ban first: this one still reports the expiry, as remote. */
    @Test
    void anExpiryAnotherServerSweptIsReportedAsRemote() {
        BanService service = started();
        service.ban(ban(ALICE, "Alice", 10_000));
        drain();
        storage.active.remove(ALICE);
        // The refresh lands before this server's sweep has seen the ban run out.
        advance(REFRESH);
        tasks.clear();
        service.maintenance();
        assertEquals(List.of("lifted Alice EXPIRED remote"), events);
        service.maintenance();
        assertEquals(List.of("lifted Alice EXPIRED remote"), events);
        assertTrue(storage.lifts.isEmpty(), storage.lifts.toString());
    }

    @Test
    void unbanAndChangeExpiry() {
        BanService service = started();
        service.ban(ban(ALICE, "Alice", 10_000));
        service.setExpiry(ALICE, Ban.PERMANENT);
        drain();
        assertTrue(storage.active.get(ALICE).isPermanent());
        assertTrue(service.unban(ALICE, LiftType.REVIVED, "Bob", "revive item").isPresent());
        drain();
        assertEquals(List.of("Alice:REVIVED:Bob"), storage.lifts);
        assertTrue(service.unban(ALICE, LiftType.PARDONED, "Admin", null).isEmpty());
        assertTrue(service.setExpiry(ALICE, 5).isEmpty());
    }

    // ------------------------------------------------------------------ other servers

    @Test
    void refreshPicksUpBansFromOtherServers() {
        BanService service = started();
        long now = clock.get();
        storage.active.put(BOB, Ban.simple(BOB, "Bob", now, now + 3_600_000, BanSource.ADMIN, null, "Admin"));
        advance(REFRESH);
        service.maintenance();
        assertEquals(Access.BANNED, service.check(BOB).access());
        assertEquals(List.of("discovered Bob"), events);

        storage.active.remove(BOB);
        advance(REFRESH);
        service.maintenance();
        assertEquals(Access.ALLOWED, service.check(BOB).access());
        assertEquals(List.of("discovered Bob", "lifted Bob OTHER remote"), events);
    }

    /** /hcb unban on a shared database: a ban another server made since the last refresh is read at once. */
    @Test
    void refreshNowReadsABanAnotherServerMadeBeforeTheNextRefresh() {
        BanService service = started();
        long now = clock.get();
        storage.active.put(BOB, Ban.simple(BOB, "Bob", now, now + 3_600_000, BanSource.ADMIN, null, "Admin"));
        assertEquals(Access.ALLOWED, service.check(BOB).access(), "not before a refresh");

        java.util.concurrent.CompletableFuture<Void> refreshed = service.refreshNow();
        drain();

        assertTrue(refreshed.isDone() && !refreshed.isCompletedExceptionally());
        assertEquals(Access.BANNED, service.check(BOB).access());
        assertTrue(service.unban(BOB, LiftType.PARDONED, "Admin", null).isPresent());
    }

    @Test
    void refreshNowFailsWhileTheDatabaseIsNotConnected() {
        storage.down = true;
        BanService service = service(false, true, 0);
        service.start();
        drain();

        java.util.concurrent.CompletableFuture<Void> refreshed = service.refreshNow();
        drain();

        assertTrue(refreshed.isCompletedExceptionally());
    }

    /** The refresh reads only player rows saved since the last read, and the whole table rarely. */
    @Test
    void refreshReadsOnlyChangedPlayerRows() {
        storage.putPlayerFromElsewhere(PlayerStats.empty(BOB, "Bob").withLives(2, clock.get()));
        BanService service = started();
        assertEquals(1, storage.calls.stream().filter("loadPlayers"::equals).count());
        assertEquals(2, service.stats(BOB).orElseThrow().lives());

        advance(REFRESH);
        storage.putPlayerFromElsewhere(PlayerStats.empty(ALICE, "Alice").withLives(1, clock.get()));
        storage.calls.clear();
        service.maintenance();
        assertEquals(List.of("clock", "loadActiveBans", "loadPlayersUpdatedSince"), storage.calls);
        assertEquals(1, service.stats(ALICE).orElseThrow().lives(), "a row saved elsewhere is picked up");
        assertEquals(2, service.stats(BOB).orElseThrow().lives(), "unchanged rows stay cached");

        // A row deleted by hand only disappears with the next full read.
        storage.players.remove(BOB);
        advance(REFRESH);
        service.maintenance();
        assertTrue(service.stats(BOB).isPresent());
        advance(BanService.FULL_PLAYER_RELOAD_MS);
        storage.calls.clear();
        service.maintenance();
        assertTrue(storage.calls.contains("loadPlayers"), storage.calls.toString());
        assertTrue(service.stats(BOB).isEmpty());
        assertTrue(service.stats(ALICE).isPresent());
    }

    @Test
    void readOnlyClientsIgnoreExpiredRowsAndCannotWrite() {
        long now = clock.get();
        storage.active.put(BOB, Ban.simple(BOB, "Bob", now - 20_000, now - 10_000, BanSource.DEATH, null, null));
        BanService service = service(true, true, 0);
        service.start();
        drain();
        for (int i = 0; i < 3; i++) {
            advance(REFRESH);
            service.maintenance();
        }
        assertTrue(events.isEmpty(), events.toString());
        assertTrue(storage.active.containsKey(BOB), "a read-only client never deletes");
        assertThrows(IllegalStateException.class, () -> service.ban(ban(ALICE, "Alice", 1_000)));
    }

    @Test
    void usesTheStorageClock() {
        storage.clockSkewMs = 120_000;
        BanService service = started();
        assertEquals(clock.get() + 120_000, service.now());
        assertEquals(120_000, service.status().clockOffsetMs());
    }

    // ------------------------------------------------------------------ misc

    @Test
    void spectatorBansDoNotKeepPlayersOut() {
        BanService service = started();
        long now = clock.get();
        service.ban(new Ban(ALICE, "Alice", now, now + 60_000, BanSource.DEATH, BanMode.SPECTATOR, 0, null, null,
                null));
        assertEquals(Access.ALLOWED, service.check(ALICE).access());
        assertTrue(service.activeBan(ALICE).isPresent());
    }

    @Test
    void nameLookupsComeFromTheCache() throws Exception {
        BanService service = started();
        service.ban(ban(ALICE, "Alice", 60_000));
        service.updateStats(BOB, "Bobby", s -> s.withFirstJoin(clock.get()));
        drain();
        assertEquals(List.of("Alice"), service.namesStartingWith("al", 10));
        assertEquals(List.of("Alice", "Bobby"), service.namesStartingWith("", 10));
        assertEquals(List.of("Alice"), service.namesStartingWith("", 1));
        assertEquals(ALICE, service.findPlayer("ALICE").get().orElseThrow().uuid());
        assertTrue(storage.calls.stream().noneMatch(c -> c.startsWith("findPlayerByName")));
        assertEquals(ALICE, service.activeBan("alice").orElseThrow().uuid());
    }

    @Test
    void unchangedStatsAreNotWritten() {
        BanService service = started();
        PlayerStats first = service.updateStats(ALICE, "Alice", s -> s.withLives(3, 1));
        drain();
        int writes = (int) storage.calls.stream().filter(c -> c.startsWith("savePlayer")).count();
        assertEquals(first, service.updateStats(ALICE, "Alice", s -> s));
        drain();
        assertEquals(writes, storage.calls.stream().filter(c -> c.startsWith("savePlayer")).count());
        assertEquals(3, service.stats(ALICE).orElseThrow().lives());
    }

    @Test
    void killerRewardCooldownSeesQueuedDeaths() throws Exception {
        BanService service = started();
        storage.writesDown = true;
        service.recordDeath(new DeathRecord(ALICE, "Alice", 5_000, null, "PLAYER", "Bob", BOB, true, 2, false,
                false, 0));
        drain();
        var future = service.lastKillerReward(BOB, ALICE);
        drain();
        assertEquals(5_000L, future.get());
    }

    @Test
    void queriesFailCleanlyWhileDisconnected() {
        storage.down = true;
        BanService service = service(false, true, 0);
        service.start();
        drain();
        var future = service.history(ALICE, 5);
        drain();
        assertTrue(future.isCompletedExceptionally());
    }

    @Test
    void storageThreadRunsMaintenanceAndStops() throws Exception {
        StorageThread thread = new StorageThread("test-storage");
        BanService service = new BanService(storage, thread, System::currentTimeMillis, log,
                new BanService.Options(false, REFRESH, RETRY, 0), true, null);
        service.start();
        thread.startMaintenance(service, 10);
        long deadline = System.currentTimeMillis() + 5_000;
        while (!service.isKnown() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(service.isKnown());
        assertTrue(thread.stop(5_000));
        service.ban(ban(ALICE, "Alice", 60_000)); // after stop: queued, not rejected
        service.close();
        assertTrue(storage.active.containsKey(ALICE), "close() flushes what is queued");
    }
}
