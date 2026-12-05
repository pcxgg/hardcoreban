package sh.pcx.hardcoreban.bukkit.hidden;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Wraps an ItemMeta in an instance of a non-public class in another package, the way Spigot's
 * package-private CraftMetaItem looks to the plugin: a Method taken from its runtime class cannot
 * be invoked from outside this package.
 */
public final class HiddenMeta {

    /** Package-private, so the proxy class implementing it is package-private too. */
    interface Hidden extends ItemMeta {
    }

    private HiddenMeta() {
    }

    public static ItemMeta wrap(ItemMeta delegate) {
        Object proxy = Proxy.newProxyInstance(Hidden.class.getClassLoader(), new Class<?>[] {Hidden.class},
                (self, method, args) -> {
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        return (ItemMeta) proxy;
    }
}
