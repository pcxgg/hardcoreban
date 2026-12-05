package sh.pcx.hardcoreban.bukkit.paper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Set;
import org.junit.jupiter.api.Test;

class AsyncCompletionTest {

    private static final Set<String> LABELS = Set.of("hardcoreban", "hcb", "hcban");

    @Test
    void splitsArgumentsAfterTheLabel() {
        assertArrayEquals(new String[] {"ban", "Al"}, AsyncCompletion.arguments("/hcb ban Al", LABELS));
    }

    @Test
    void keepsTheEmptyWordBeingTyped() {
        assertArrayEquals(new String[] {"ban", ""}, AsyncCompletion.arguments("/hardcoreban ban ", LABELS));
        assertArrayEquals(new String[] {""}, AsyncCompletion.arguments("/hcb ", LABELS));
    }

    @Test
    void acceptsTheNamespacedLabel() {
        assertArrayEquals(new String[] {"li"}, AsyncCompletion.arguments("/hardcoreban:hcb li", LABELS));
        assertNull(AsyncCompletion.arguments("/other:hcb li", LABELS));
    }

    @Test
    void ignoresOtherCommandsAndBareLabels() {
        assertNull(AsyncCompletion.arguments("/ban Alice", LABELS));
        assertNull(AsyncCompletion.arguments("/hcb", LABELS));
    }
}
