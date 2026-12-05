package sh.pcx.hardcoreban.common.config;

/**
 * The {@code effects} section: cosmetic extras, all off by default.
 *
 * @param lightningOnBan      harmless lightning where a death bans
 * @param lightningOnLifeLost harmless lightning where a death costs a life but does not ban
 * @param livesInPlayerList   the {@code lives-prefix} message in front of the name in the
 *                            player list (only while lives are on)
 */
public record EffectsSettings(boolean lightningOnBan, boolean lightningOnLifeLost, boolean livesInPlayerList) {

    static EffectsSettings read(ConfigReader reader) {
        return new EffectsSettings(
                reader.bool("effects.lightning.on-ban", false),
                reader.bool("effects.lightning.on-life-lost", false),
                reader.bool("effects.lives-prefix.player-list", false));
    }
}
