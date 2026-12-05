package sh.pcx.hardcoreban.common.config;

import java.util.List;

/**
 * The {@code command-hooks} section: console commands run on ban events. All empty by default.
 *
 * @param onBan          after any ban is issued (death or admin)
 * @param onReturn       when a player is back in the game for the first time after a ban
 * @param onRevive       after a player is revived
 * @param onLifeLost     after a death costs a life (the last one too)
 * @param replaceBan     a death that would ban runs {@code replaceCommands} instead of a
 *                       HardcoreBan ban
 * @param replaceCommands the commands that replace the ban
 */
public record CommandHookSettings(List<String> onBan, List<String> onReturn, List<String> onRevive,
                                  List<String> onLifeLost, boolean replaceBan, List<String> replaceCommands) {

    static CommandHookSettings read(ConfigReader reader) {
        boolean replace = reader.bool("command-hooks.replace-ban.enabled", false);
        List<String> replaceCommands = commands(reader, "command-hooks.replace-ban.commands");
        if (replace && replaceCommands.isEmpty()) {
            reader.problem("command-hooks.replace-ban.enabled is true but no commands are listed; "
                    + "deaths ban as usual");
            replace = false;
        }
        return new CommandHookSettings(
                commands(reader, "command-hooks.on-ban"),
                commands(reader, "command-hooks.on-return"),
                commands(reader, "command-hooks.on-revive"),
                commands(reader, "command-hooks.on-life-lost"),
                replace,
                replaceCommands);
    }

    private static List<String> commands(ConfigReader reader, String path) {
        return reader.stringList(path, List.of()).stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
