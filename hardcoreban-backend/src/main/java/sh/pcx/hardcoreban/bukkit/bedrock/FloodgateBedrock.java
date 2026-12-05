package sh.pcx.hardcoreban.bukkit.bedrock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Floodgate's API through reflection, so the plugin neither compiles nor links against
 * Floodgate and loads the same with or without it. Uses {@code FloodgateApi.getInstance()},
 * {@code getPlayerPrefix()} and {@code getUuidFor(String)}, which are stable across Floodgate 2.x.
 */
final class FloodgateBedrock implements Bedrock {

    static final String API_CLASS = "org.geysermc.floodgate.api.FloodgateApi";

    private final Object api;
    private final Method getPlayerPrefix;
    private final Method getUuidFor;

    private FloodgateBedrock(Object api, Method getPlayerPrefix, Method getUuidFor) {
        this.api = api;
        this.getPlayerPrefix = getPlayerPrefix;
        this.getUuidFor = getUuidFor;
    }

    static FloodgateBedrock load(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> type = Class.forName(API_CLASS, true, loader);
        Object api = type.getMethod("getInstance").invoke(null);
        if (api == null) {
            throw new IllegalStateException("FloodgateApi.getInstance() returned null");
        }
        FloodgateBedrock bedrock = new FloodgateBedrock(api, type.getMethod("getPlayerPrefix"),
                type.getMethod("getUuidFor", String.class));
        bedrock.prefix();
        return bedrock;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String prefix() {
        try {
            Object prefix = getPlayerPrefix.invoke(api);
            return prefix == null ? "" : prefix.toString();
        } catch (IllegalAccessException | InvocationTargetException e) {
            return "";
        }
    }

    @Override
    public CompletableFuture<Optional<UUID>> uuidFor(String gamertag) {
        try {
            Object result = getUuidFor.invoke(api, gamertag);
            if (result instanceof CompletableFuture<?> future) {
                return future.handle((uuid, error) -> error == null && uuid instanceof UUID id
                        ? Optional.of(id) : Optional.<UUID>empty());
            }
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
            // Unknown gamertag or no connection to Geyser's API: treated as not found.
        }
        return CompletableFuture.completedFuture(Optional.empty());
    }
}
