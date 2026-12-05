package sh.pcx.hardcoreban.common.config;

import java.net.URI;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * The {@code webhooks} section: Discord webhook messages for ban events. Off by default.
 *
 * @param enabled   master switch
 * @param url       the Discord webhook URL; blank switches webhooks off
 * @param username  name the messages are posted under, blank for the webhook's own
 * @param avatarUrl avatar the messages are posted with, blank for the webhook's own
 * @param events    one template per event
 */
public record WebhookSettings(boolean enabled, String url, String username, String avatarUrl,
                              Map<Event, Template> events) {

    /** What a message is sent for. */
    public enum Event {
        /** A death or an admin issued a ban. */
        BAN("{player} was banned", "**{player}** is banned for {duration} ({source}).\nReason: {reason}",
                0xE74C3C),
        /** An admin lifted a ban. */
        UNBAN("{player} was pardoned", "**{by}** lifted the ban of **{player}**.\nReason: {reason}", 0x2ECC71),
        /** A player or admin revived a banned player. */
        REVIVE("{player} was revived", "**{by}** revived **{player}**.", 0xF1C40F),
        /** A ban ran out. */
        EXPIRE("{player}'s ban has ended", "The {duration} ban of **{player}** has ended.", 0x3498DB);

        private final String title;
        private final String description;
        private final int color;

        Event(String title, String description, int color) {
            this.title = title;
            this.description = description;
            this.color = color;
        }

        /** The section name in config.yml. */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One event's embed. Placeholders are written {@code {player}}.
     *
     * @param color RGB
     */
    public record Template(boolean enabled, String title, String description, int color) {
    }

    /** Whether anything at all is sent for {@code event}. */
    public boolean sends(Event event) {
        Template template = events.get(event);
        return enabled && !url.isBlank() && template != null && template.enabled();
    }

    static WebhookSettings read(ConfigReader reader) {
        boolean enabled = reader.bool("webhooks.enabled", false);
        String url = reader.string("webhooks.url", "").trim();
        if (!url.isEmpty() && !validUrl(url)) {
            reader.problem("webhooks.url: '" + url + "' is not an http(s) URL; webhooks are off");
            url = "";
        }
        if (enabled && url.isEmpty()) {
            reader.problem("webhooks.enabled is true but webhooks.url is empty; webhooks are off");
        }
        Map<Event, Template> events = new EnumMap<>(Event.class);
        for (Event event : Event.values()) {
            String path = "webhooks." + event.key();
            events.put(event, new Template(
                    reader.bool(path + ".enabled", true),
                    reader.string(path + ".title", event.title),
                    reader.string(path + ".description", event.description),
                    color(reader, path + ".color", event.color)));
        }
        return new WebhookSettings(enabled, url,
                reader.string("webhooks.username", "HardcoreBan").trim(),
                reader.string("webhooks.avatar-url", "").trim(),
                Map.copyOf(events));
    }

    private static boolean validUrl(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            return (scheme.equals("https") || scheme.equals("http")) && uri.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** "#RRGGBB", "RRGGBB" or a decimal number. */
    private static int color(ConfigReader reader, String path, int def) {
        String text = reader.string(path, null);
        if (text == null) {
            return def;
        }
        String t = text.trim();
        try {
            int value = t.startsWith("#") ? Integer.parseInt(t.substring(1), 16)
                    : t.length() == 6 && !t.chars().allMatch(Character::isDigit) ? Integer.parseInt(t, 16)
                    : Integer.parseInt(t);
            if (value < 0 || value > 0xFFFFFF) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException e) {
            reader.problem(path + ": '" + text + "' is not a colour such as \"#E74C3C\", using the default");
            return def;
        }
    }
}
