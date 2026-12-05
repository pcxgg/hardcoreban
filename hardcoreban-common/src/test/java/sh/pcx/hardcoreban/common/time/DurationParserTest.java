package sh.pcx.hardcoreban.common.time;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sh.pcx.hardcoreban.common.model.Ban;

class DurationParserTest {

    @Test
    void parsesSingleUnits() {
        assertEquals(Duration.ofMinutes(30).toMillis(), DurationParser.parse("30m").toMillis());
        assertEquals(Duration.ofHours(12).toMillis(), DurationParser.parse("12h").toMillis());
        assertEquals(Duration.ofDays(7).toMillis(), DurationParser.parse("7d").toMillis());
        assertEquals(Duration.ofDays(14).toMillis(), DurationParser.parse("2w").toMillis());
        assertEquals(45_000L, DurationParser.parse("45s").toMillis());
    }

    @Test
    void parsesCombinationsSpacesAndLongUnitNames() {
        assertEquals(Duration.ofHours(36).toMillis(), DurationParser.parse("1d12h").toMillis());
        assertEquals(Duration.ofHours(36).toMillis(), DurationParser.parse("1 day, 12 hours").toMillis());
        assertEquals(Duration.ofMinutes(90).toMillis(), DurationParser.parse(" 1H 30M ").toMillis());
    }

    @ParameterizedTest
    @ValueSource(strings = {"permanent", "PERM", "forever", "never", "-1"})
    void permanentWords(String text) {
        BanDuration duration = DurationParser.parse(text);
        assertTrue(duration.isPermanent());
        assertEquals(Ban.PERMANENT, duration.toMillis());
        assertEquals(Ban.PERMANENT, duration.expiryFrom(1_000L));
    }

    /** 1.1.x computed {@code amount * 60 * 60 * 1000} in int: anything above ~24.8 days wrapped. */
    @Test
    void longBansDoNotOverflow() {
        long thirtyDays = 30L * 24 * 60 * 60 * 1000;
        assertTrue(thirtyDays > Integer.MAX_VALUE);
        assertEquals(thirtyDays, DurationParser.parse("30d").toMillis());
        assertEquals(thirtyDays, DurationParser.parse("720h").toMillis());
        assertEquals(thirtyDays, DurationParser.fromLegacy("hours", 720).toMillis());
        assertEquals(Duration.ofDays(3650).toMillis(), DurationParser.parse("3650d").toMillis());
        long now = 1_700_000_000_000L;
        assertEquals(now + thirtyDays, DurationParser.parse("30d").expiryFrom(now));
    }

    @Test
    void expirySaturatesInsteadOfWrapping() {
        BanDuration huge = DurationParser.parse("15000000000w");
        assertEquals(Ban.PERMANENT, huge.expiryFrom(Long.MAX_VALUE - 10));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "abc", "10", "10x", "0m", "m10", "99999999999999999999d",
            "9223372036854775807w"})
    void rejectsBadInput(String text) {
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse(text));
    }

    @Test
    void rejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> DurationParser.parse(null));
    }

    @Test
    void legacyUnitsFallBackToHours() {
        assertEquals(Duration.ofMinutes(15).toMillis(), DurationParser.fromLegacy("minutes", 15).toMillis());
        assertEquals(Duration.ofHours(15).toMillis(), DurationParser.fromLegacy("weeks", 15).toMillis());
        assertEquals(Duration.ofHours(15).toMillis(), DurationParser.fromLegacy(null, 15).toMillis());
        assertThrows(IllegalArgumentException.class, () -> DurationParser.fromLegacy("hours", 0));
    }

    @Test
    void toStringRoundTrips() {
        for (String text : new String[] {"30m", "12h", "7d", "1d12h30m5s", "permanent"}) {
            BanDuration duration = DurationParser.parse(text);
            assertEquals(text, duration.toString());
            assertEquals(duration, DurationParser.parse(duration.toString()));
        }
        assertEquals("14d", DurationParser.parse("2w").toString());
    }
}
