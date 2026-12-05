package sh.pcx.hardcoreban.bukkit.paper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.inventory.meta.ItemMeta;
import sh.pcx.hardcoreban.bukkit.platform.Text;

/**
 * {@link Text} on the server's own Adventure and MiniMessage (Paper and Folia). Compiled
 * against Adventure 4 (Paper 1.21.1) so it links on Adventure 4 and 5 servers alike.
 */
final class PaperText implements Text {

    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    Component render(String template, Map<String, String> placeholders) {
        List<TagResolver> resolvers = new ArrayList<>(placeholders.size());
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            resolvers.add(Placeholder.unparsed(entry.getKey(), entry.getValue() == null ? "" : entry.getValue()));
        }
        return miniMessage.deserialize(template, TagResolver.resolver(resolvers));
    }

    @Override
    public void send(CommandSender to, String template, Map<String, String> placeholders) {
        to.sendMessage(render(template, placeholders));
    }

    @Override
    public void kick(Player player, String template, Map<String, String> placeholders) {
        player.kick(render(template, placeholders));
    }

    @Override
    public void disallow(AsyncPlayerPreLoginEvent event, AsyncPlayerPreLoginEvent.Result result, String template,
                         Map<String, String> placeholders) {
        event.disallow(result, render(template, placeholders));
    }

    @Override
    public void decorate(ItemMeta meta, String nameTemplate, List<String> loreTemplates,
                         Map<String, String> placeholders) {
        meta.displayName(item(nameTemplate, placeholders));
        List<Component> lore = new ArrayList<>(loreTemplates.size());
        for (String line : loreTemplates) {
            lore.add(item(line, placeholders));
        }
        meta.lore(lore.isEmpty() ? null : lore);
    }

    private Component item(String template, Map<String, String> placeholders) {
        return render(template, placeholders).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    @Override
    public String plain(String template, Map<String, String> placeholders) {
        return PlainTextComponentSerializer.plainText().serialize(render(template, placeholders));
    }
}
