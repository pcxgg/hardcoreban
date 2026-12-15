package sh.pcx.hardcoreban.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.config.ProxySettings;
import sh.pcx.hardcoreban.common.config.StorageSettings;
import sh.pcx.hardcoreban.common.config.StorageType;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.service.BanService;
import sh.pcx.hardcoreban.common.service.PluginLog;
import sh.pcx.hardcoreban.common.storage.SqlBanStorage;

/**
 * The proxy's connection decisions, reading through a real read-only storage what a backend
 * {@link BanService} wrote. SQLite stands in for the shared MySQL/MariaDB database: the read
 * path is the same SQL, and a real MySQL server and Velocity proxy are not available here.
 */
class ConnectGateTest {

    private static final long HOUR = 3_600_000L;
    private static final long STALE_AFTER = 120_000L;

    @TempDir
    Path dataFolder;

    /**
     * Real time plus a test-controlled jump. SQLite storage reports the real clock, and the
     * service treats a gap of a second or more as clock skew to correct, so the test clock
     * only jumps between refreshes.
     */
    private final AtomicLong jump = new AtomicLong();
    private final Clock clock = new Clock();
    private final List<BanService> services = new ArrayList<>();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    private final class Clock {
        long get() {
            return System.currentTimeMillis() + jump.get();
        }

        void addAndGet(long ms) {
            jump.addAndGet(ms);
        }
    }

    @AfterEach
    void close() {
        services.forEach(BanService::close);
    }

    private StorageSettings storage() {
        return new StorageSettings(StorageType.SQLITE, "bans.db", "localhost", 3306, "minecraft", "root", "",
                false, true, Map.of(), StorageSettings.DEFAULT_TABLE_PREFIX, 1, 5_000, 10_000, 10_000);
    }

    private ProxySettings settings(boolean failClosed) {
        return new ProxySettings(Set.of("hardcore", "hardcore2"), failClosed, STALE_AFTER, false,
                ProxySettings.DEFAULT_TITLE, ProxySettings.DEFAULT_SUBTITLE, ProxySettings.DEFAULT_CHAT,
                ProxySettings.DEFAULT_UNAVAILABLE, storage(), "", ProxySettings.DEFAULT_REDIRECTED);
    }

    /** The backend: writes bans. The executor runs maintenance inline. */
    private BanService backend() {
        BanService service = new BanService(new SqlBanStorage(storage(), dataFolder, false, s -> { }),
                Runnable::run, clock::get, QUIET, new BanService.Options(false, 10_000, 10_000, 0), true, null);
        services.add(service);
        service.start();
        return service;
    }

    /** The proxy: read-only, and the ban list goes stale after {@link #STALE_AFTER}. */
    private BanService proxy(boolean failClosed) {
        BanService service = new BanService(new SqlBanStorage(storage(), dataFolder, true, s -> { }),
                Runnable::run, clock::get, QUIET, new BanService.Options(true, 1, 10_000, STALE_AFTER),
                failClosed, null);
        services.add(service);
        return service;
    }

    private Ban ban(UUID uuid, String name, long length, BanMode mode) {
        long now = clock.get();
        return new Ban(uuid, name, now, length < 0 ? Ban.PERMANENT : now + length, BanSource.DEATH, mode, 0,
                null, "death", null);
    }

    @Test
    void refusesABannedPlayerOnEveryHardcoreServerOnly() {
        BanService backend = backend();
        backend.ban(ban(alice, "Alice", 2 * HOUR, BanMode.BAN));
        backend.maintenance();

        BanService proxy = proxy(true);
        proxy.start();
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> proxy);

        ConnectGate.Decision decision = gate.decide(alice, "hardcore");
        assertEquals(ConnectGate.Outcome.BANNED, decision.outcome());
        assertEquals("Alice", decision.ban().name());
        assertTrue(decision.remainingMs() > 2 * HOUR - 60_000 && decision.remainingMs() <= 2 * HOUR,
                "remaining " + decision.remainingMs());
        assertEquals(ConnectGate.Outcome.BANNED, gate.decide(alice, "HardCore2").outcome(),
                "server names are not case-sensitive");
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "lobby").outcome());
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(bob, "hardcore").outcome());
    }

    @Test
    void picksUpBansAndPardonsOnTheNextRefresh() {
        BanService backend = backend();
        BanService proxy = proxy(true);
        proxy.start();
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> proxy);
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "hardcore").outcome());

        backend.ban(ban(alice, "Alice", -1, BanMode.BAN));
        backend.maintenance();
        clock.addAndGet(5);
        proxy.maintenance();
        ConnectGate.Decision decision = gate.decide(alice, "hardcore");
        assertEquals(ConnectGate.Outcome.BANNED, decision.outcome());
        assertEquals(Ban.PERMANENT, decision.remainingMs());
        assertEquals("permanent", ProxyText.timeLeft(decision.remainingMs()));

        backend.unban(alice, LiftType.PARDONED, "console", null);
        backend.maintenance();
        clock.addAndGet(5);
        proxy.maintenance();
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "hardcore").outcome());
    }

    @Test
    void expiredBansNoLongerKeepThePlayerOut() {
        BanService backend = backend();
        backend.ban(ban(alice, "Alice", 30_000, BanMode.BAN));
        backend.maintenance();
        BanService proxy = proxy(true);
        proxy.start();
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> proxy);
        assertEquals(ConnectGate.Outcome.BANNED, gate.decide(alice, "hardcore").outcome());

        clock.addAndGet(30_000);
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "hardcore").outcome());
    }

    @Test
    void letsSpectatorModePlayersThrough() {
        BanService backend = backend();
        backend.ban(ban(alice, "Alice", HOUR, BanMode.SPECTATOR));
        backend.maintenance();
        BanService proxy = proxy(true);
        proxy.start();
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> proxy);
        assertTrue(proxy.activeBan(alice).isPresent());
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "hardcore").outcome());
    }

    @Test
    void anUnreadBanListFailsClosedOrOpenAsConfigured() {
        // The backend has not created the schema yet: the read-only proxy cannot load anything.
        BanService closed = proxy(true);
        closed.start();
        assertEquals(ConnectGate.Outcome.UNAVAILABLE,
                new ConnectGate(() -> settings(true), () -> closed).decide(alice, "hardcore").outcome());
        assertEquals(ConnectGate.Outcome.ALLOW,
                new ConnectGate(() -> settings(true), () -> closed).decide(alice, "lobby").outcome(),
                "other servers are never affected");

        BanService open = proxy(false);
        open.start();
        assertEquals(ConnectGate.Outcome.ALLOW,
                new ConnectGate(() -> settings(false), () -> open).decide(alice, "hardcore").outcome());
    }

    @Test
    void aStaleBanListCountsAsUnknown() {
        backend();
        BanService proxy = proxy(true);
        proxy.start();
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> proxy);
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(bob, "hardcore").outcome());

        // No refresh for longer than stale-after (the database went away, say).
        clock.addAndGet(STALE_AFTER + 1);
        assertEquals(ConnectGate.Outcome.UNAVAILABLE, gate.decide(bob, "hardcore").outcome());
    }

    @Test
    void enforcesNothingWithoutStorage() {
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> null);
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "hardcore").outcome());
    }

    private static final PluginLog QUIET = new PluginLog() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
        }

        @Override
        public void error(String message, Throwable error) {
        }

        @Override
        public void debug(String message) {
        }
    };

    /** With no database known (config.yml unreadable) fail-closed refuses the hardcore servers. */
    @Test
    void anUnknownDatabaseRefusesTheHardcoreServers() {
        BanService unknown = new BanService(
                new sh.pcx.hardcoreban.common.storage.UnavailableStorage("config.yml cannot be read"),
                Runnable::run, System::currentTimeMillis, QUIET,
                new BanService.Options(true, 10_000, 10_000, 0), true, null);
        unknown.start();
        unknown.maintenance();
        ConnectGate gate = new ConnectGate(() -> settings(true), () -> unknown);

        assertEquals(ConnectGate.Outcome.UNAVAILABLE, gate.decide(alice, "hardcore").outcome());
        assertEquals(ConnectGate.Outcome.ALLOW, gate.decide(alice, "lobby").outcome());
    }
}
