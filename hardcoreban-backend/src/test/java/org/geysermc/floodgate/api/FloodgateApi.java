package org.geysermc.floodgate.api;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Test stand-in for Floodgate's API, with the same names and signatures as the methods
 * HardcoreBan calls through reflection. Floodgate itself is not on any classpath.
 */
public interface FloodgateApi {

    static FloodgateApi getInstance() {
        return Holder.api;
    }

    String getPlayerPrefix();

    CompletableFuture<UUID> getUuidFor(String gamertag);

    /** Set by tests. */
    final class Holder {
        public static volatile FloodgateApi api;

        private Holder() {
        }
    }
}
