package sh.pcx.hardcoreban.common.world;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorldMatcherTest {

    /** 1.1.x compared against one exact name, so Nether and End deaths were never banned. */
    @Test
    void includesNetherAndEndOfListedWorldsByDefault() {
        WorldMatcher matcher = new WorldMatcher(false, List.of("world"), true);
        assertTrue(matcher.matches("world"));
        assertTrue(matcher.matches("world_nether"));
        assertTrue(matcher.matches("world_the_end"));
        assertTrue(matcher.matches("WORLD_Nether"));
        assertFalse(matcher.matches("lobby"));
        assertFalse(matcher.matches("lobby_nether"));
        assertFalse(matcher.matches("other_world"));
        assertFalse(matcher.matches(null));
    }

    @Test
    void exactMatchWhenDimensionsAreOff() {
        WorldMatcher matcher = new WorldMatcher(false, List.of("world"), false);
        assertTrue(matcher.matches("world"));
        assertFalse(matcher.matches("world_nether"));
        assertFalse(matcher.matches("world_the_end"));
    }

    @Test
    void severalWorlds() {
        WorldMatcher matcher = new WorldMatcher(false, Arrays.asList("hc1", " HC2 ", null, ""), true);
        assertTrue(matcher.matches("hc1"));
        assertTrue(matcher.matches("hc2_the_end"));
        assertFalse(matcher.matches("hc3"));
    }

    @Test
    void affectAllWorlds() {
        WorldMatcher matcher = new WorldMatcher(true, List.of(), true);
        assertTrue(matcher.matches("anything"));
        assertTrue(matcher.matches(null));
    }

    @Test
    void aListedNetherWorldMatchesItself() {
        WorldMatcher matcher = new WorldMatcher(false, List.of("world_nether"), true);
        assertTrue(matcher.matches("world_nether"));
        assertFalse(matcher.matches("world"));
    }
}
