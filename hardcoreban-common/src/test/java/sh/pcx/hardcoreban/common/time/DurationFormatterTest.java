package sh.pcx.hardcoreban.common.time;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import sh.pcx.hardcoreban.common.model.Ban;

class DurationFormatterTest {

    @Test
    void formatsLargestThreeUnits() {
        assertEquals("1d 2h 3m", DurationFormatter.format(((26 * 60) + 3) * 60_000L + 4_000));
        assertEquals("45s", DurationFormatter.format(45_000));
        assertEquals("30d", DurationFormatter.format(30L * 86_400_000));
    }

    @Test
    void roundsUpToWholeSeconds() {
        assertEquals("1d", DurationFormatter.format(86_400_000L - 1));
        assertEquals("1s", DurationFormatter.format(1));
        assertEquals("0s", DurationFormatter.format(0));
    }

    @Test
    void permanentAndNegative() {
        assertEquals("permanent", DurationFormatter.format(Ban.PERMANENT));
        assertEquals("permanent", DurationFormatter.format(-1));
        assertEquals("permanent", DurationFormatter.compact(Ban.PERMANENT));
    }

    @Test
    void compactKeepsEveryUnit() {
        assertEquals("1d2h3m4s", DurationFormatter.compact(((26 * 60 + 3) * 60 + 4) * 1000L));
    }
}
