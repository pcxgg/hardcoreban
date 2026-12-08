package sh.pcx.hardcoreban.bukkit.config;

import java.util.Set;
import java.util.TreeSet;
import sh.pcx.hardcoreban.bukkit.testkit.MessagesContract;

/** The test kit's {@link MessagesContract} for messages.yml and the code that sends it. */
class MessagesContractTest extends MessagesContract {

    /** The ban menu (AdminGui) is in the gui package. */
    @Override
    protected Set<String> playerFacingPackages() {
        return Set.of("command", "listener", "menu", "gui");
    }

    /**
     * Keys the code builds in a variable before it looks them up, which the kit's scan only sees
     * inside a sending call: the death causes and ban sources ({@code String key = "cause-" + name}
     * in Enforcement, shown in the ban and history lines) and the lore of a menu button
     * ({@code key + "-lore"} in AdminGui).
     */
    @Override
    protected Set<String> sentElsewhere() {
        Set<String> keys = new TreeSet<>();
        try {
            for (String key : english().getKeys(false)) {
                if (key.startsWith("cause-") || key.startsWith("source-")) {
                    keys.add(key);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("messages.yml cannot be read", e);
        }
        keys.add("gui-pardon-lore");
        return keys;
    }
}
