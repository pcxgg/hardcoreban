package sh.pcx.hardcoreban.bukkit.spigot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.platform.bukkit.BukkitAudiences;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import sh.pcx.hardcoreban.bukkit.platform.Text;

/**
 * {@link Text} on Spigot, which ships no Adventure. Uses MiniMessage and
 * adventure-platform-bukkit from the plugin jar, relocated to {@code sh.pcx.hardcoreban.lib.kyori}
 * at build time. Chat goes through the audience; kick and login screens take legacy strings
 * on Spigot, so those are serialized with hex colour support.
 */
final class SpigotText implements Text {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character(LegacyComponentSerializer.SECTION_CHAR)
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private final BukkitAudiences audiences;

    SpigotText(Plugin plugin) {
        this.audiences = BukkitAudiences.create(plugin);
    }

    private Component render(String template, Map<String, String> placeholders) {
        List<TagResolver> resolvers = new ArrayList<>(placeholders.size());
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            resolvers.add(Placeholder.unparsed(entry.getKey(), entry.getValue() == null ? "" : entry.getValue()));
        }
        return miniMessage.deserialize(template, TagResolver.resolver(resolvers));
    }

    @Override
    public void send(CommandSender to, String template, Map<String, String> placeholders) {
        audiences.sender(to).sendMessage(render(template, placeholders));
    }

    @Override
    public void kick(Player player, String template, Map<String, String> placeholders) {
        player.kickPlayer(LEGACY.serialize(render(template, placeholders)));
    }

    @Override
    public void disallow(AsyncPlayerPreLoginEvent event, AsyncPlayerPreLoginEvent.Result result, String template,
                         Map<String, String> placeholders) {
        event.disallow(result, LEGACY.serialize(render(template, placeholders)));
    }

    @Override
    public void decorate(ItemMeta meta, String nameTemplate, List<String> loreTemplates,
                         Map<String, String> placeholders) {
        // Spigot turns legacy text that starts with a colour into a non-italic name.
        meta.setDisplayName(LEGACY.serialize(render(nameTemplate, placeholders)));
        List<String> lore = new ArrayList<>(loreTemplates.size());
        for (String line : loreTemplates) {
            lore.add(LEGACY.serialize(render(line, placeholders)));
        }
        meta.setLore(lore.isEmpty() ? null : lore);
    }

    @Override
    public String plain(String template, Map<String, String> placeholders) {
        return PlainTextComponentSerializer.plainText().serialize(render(template, placeholders));
    }

    @Override
    public void close() {
        audiences.close();
    }
}
