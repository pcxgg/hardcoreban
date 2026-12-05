package sh.pcx.hardcoreban.bukkit.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import sh.pcx.hardcoreban.common.config.ConfigSource;

/** A {@link ConfigSource} over a Bukkit configuration; sections come back as maps. */
public final class BukkitConfigSource implements ConfigSource {

    private final ConfigurationSection root;

    public BukkitConfigSource(ConfigurationSection root) {
        this.root = root;
    }

    @Override
    public Object get(String path) {
        return convert(root.get(path));
    }

    private static Object convert(Object value) {
        if (value instanceof ConfigurationSection section) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
                map.put(entry.getKey(), convert(entry.getValue()));
            }
            return map;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object element : list) {
                out.add(convert(element));
            }
            return out;
        }
        return value;
    }
}
