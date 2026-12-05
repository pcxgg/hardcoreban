package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CombatTrackerTest {

    private final AtomicLong clock = new AtomicLong(1_000);
    private final CombatTracker tracker = new CombatTracker(clock::get);
    private final UUID alice = UUID.randomUUID();

    private CombatTracker.Tag tagFor(long ms) {
        return new CombatTracker.Tag(clock.get() + ms, null, "ZOMBIE", DeathCauses.MOB);
    }

    @Test
    void onlyANewTagAsksForAWarning() {
        assertTrue(tracker.tag(alice, tagFor(15_000)));
        clock.addAndGet(5_000);
        assertFalse(tracker.tag(alice, tagFor(15_000)), "re-tagged while in combat");
        clock.addAndGet(15_000);
        assertFalse(tracker.active(alice).isPresent());
        assertTrue(tracker.tag(alice, tagFor(15_000)), "the old tag had run out");
    }

    @Test
    void takeRemovesTheTagAndIgnoresExpiredOnes() {
        tracker.tag(alice, tagFor(1_000));
        assertEquals("ZOMBIE", tracker.take(alice).orElseThrow().attackerName());
        assertFalse(tracker.take(alice).isPresent());

        tracker.tag(alice, tagFor(1_000));
        clock.addAndGet(1_000);
        assertFalse(tracker.take(alice).isPresent(), "ran out exactly at its end");
    }

    @Test
    void clearForgetsTheTag() {
        tracker.tag(alice, tagFor(1_000));
        tracker.clear(alice);
        assertFalse(tracker.active(alice).isPresent());
    }
}
