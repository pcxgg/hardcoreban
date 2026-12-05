package sh.pcx.hardcoreban.velocity;

import java.util.Map;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.time.DurationFormatter;

/** Renders the proxy's MiniMessage templates. Placeholder values are always escaped. */
public final class ProxyText {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    /** 1.1.x wrote {@code {time}}; 2.0 uses MiniMessage tags ({@code <time>}). */
    private static final Pattern LEGACY_PLACEHOLDER = Pattern.compile("\\{([a-z][a-z0-9_-]*)}");

    private ProxyText() {
    }

    /**
     * @param placeholders lowercase tag names (without brackets) and their literal values
     */
    public static Component render(String template, Map<String, String> placeholders) {
        TagResolver.Builder resolvers = TagResolver.builder();
        placeholders.forEach((name, value) -> resolvers.resolver(Placeholder.unparsed(name, value)));
        return MINI.deserialize(LEGACY_PLACEHOLDER.matcher(template).replaceAll("<$1>"), resolvers.build());
    }

    public static Component render(String template) {
        return render(template, Map.of());
    }

    /** "1d 2h 3m", or "permanent". */
    public static String timeLeft(long remainingMs) {
        return remainingMs == Ban.PERMANENT ? "permanent" : DurationFormatter.format(remainingMs);
    }
}
