package sh.pcx.hardcoreban.common.config;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import sh.pcx.hardcoreban.common.time.BanDuration;
import sh.pcx.hardcoreban.common.world.WorldMatcher;

/**
 * The Paper plugin's {@code config.yml}, validated. Lives in the common module so the
 * validation rules can be tested without a server.
 *
 * @param banDuration    length of a death ban
 * @param worlds         which worlds count as hardcore
 * @param setSpectator   put the player into spectator between death and kick
 * @param kickDelayTicks ticks between death and kick
 * @param resetGameMode  Bukkit GameMode name restored after a ban ends
 * @param failClosed     deny logins while the ban database has never been read
 * @param debug          verbose logging
 * @param lives          lives (off by default)
 * @param killerReward   a killer gains a life (off by default)
 * @param escalation     ban length by ban level (constant by default)
 * @param ranks          permission-based overrides, highest priority first
 * @param gracePeriodMs  deaths in a player's first this-many milliseconds do not count; 0 = off
 * @param deathCauses    which kinds of death count
 * @param combatLog      leaving while in combat counts as a death (off by default)
 * @param spectatorMode  death bans keep the player online as a spectator (off by default)
 * @param revive         the player-usable revive item (off by default)
 * @param displays       action bar and boss bar (off by default)
 * @param effects        lightning and the lives prefix in the player list (off by default)
 * @param webhooks       Discord webhook messages (off by default)
 * @param commandHooks   console commands on ban events (none by default)
 * @param adminGui       the /hardcoreban gui menu (on by default)
 * @param stats          /hardcoreban stats and top (on by default)
 * @param service        what HardcoreBan asks the PCX service (api.pcx.sh) for (on by default)
 * @param language       a language code: one of {@link #LANGUAGES}, or one whose messages file was
 *                       downloaded into the data folder (the loader falls back to English otherwise)
 */
public record PaperSettings(BanDuration banDuration, WorldMatcher worlds, boolean setSpectator,
                            int kickDelayTicks, String resetGameMode, boolean failClosed,
                            boolean debug, StorageSettings storage, LivesSettings lives,
                            KillerRewardSettings killerReward, EscalationSettings escalation,
                            List<RankSettings> ranks, long gracePeriodMs, DeathCauseFilter deathCauses,
                            CombatLogSettings combatLog, SpectatorSettings spectatorMode,
                            ReviveSettings revive, DisplaySettings displays, EffectsSettings effects,
                            WebhookSettings webhooks, CommandHookSettings commandHooks,
                            AdminGuiSettings adminGui, StatsSettings stats, ServiceSettings service,
                            String language) {

    /**
     * Current {@code config-version}. 1.1.x files have none; 2.0.0 wrote 2, which lacks the
     * {@code service} section; 3 (2.1.0 and 2.1.1) lacks {@code storage.mysql.ssl-verify}.
     */
    public static final int CONFIG_VERSION = 4;

    /** The {@code config-version} that introduced {@code storage.mysql.ssl-verify} (2.1.2). */
    public static final int SSL_VERIFY_SINCE = 4;

    /** Languages with a bundled messages file; English is the fallback for all of them. */
    public static final List<String> LANGUAGES = List.of("en", "de", "es", "fr", "it", "pl");

    /**
     * What a language code looks like, here and on the PCX service: {@code de}, {@code pt_br}.
     */
    public static final Pattern LANGUAGE_CODE = Pattern.compile("[a-z]{2,3}([_-][a-z0-9]{2,8})?");

    private static final Set<String> GAME_MODES = Set.of("SURVIVAL", "ADVENTURE", "CREATIVE");

    /** The same settings in another language; the loader's fallback to English. */
    public PaperSettings withLanguage(String other) {
        return new PaperSettings(banDuration, worlds, setSpectator, kickDelayTicks, resetGameMode, failClosed, debug,
                storage, lives, killerReward, escalation, ranks, gracePeriodMs, deathCauses, combatLog, spectatorMode,
                revive, displays, effects, webhooks, commandHooks, adminGui, stats, service, other);
    }

    public static PaperSettings read(ConfigReader reader) {
        BanDuration duration = reader.duration("ban-duration", "24h");

        boolean allWorlds = reader.bool("worlds.affect-all-worlds", false);
        List<String> worldNames = reader.stringList("worlds.hardcore-worlds", List.of("world"));
        boolean dimensions = reader.bool("worlds.include-dimensions", true);
        WorldMatcher worlds = new WorldMatcher(allWorlds, worldNames, dimensions);
        if (!allWorlds && worlds.worlds().isEmpty()) {
            reader.problem("worlds.hardcore-worlds: no worlds listed and affect-all-worlds is false, "
                    + "so no death will ever be banned");
        }

        String gameMode = reader.string("reset-gamemode", "SURVIVAL").trim().toUpperCase(Locale.ROOT);
        if (!GAME_MODES.contains(gameMode)) {
            reader.problem("reset-gamemode: '" + gameMode + "' is not SURVIVAL, ADVENTURE or CREATIVE, "
                    + "using SURVIVAL");
            gameMode = "SURVIVAL";
        }

        long grace = reader.millisOrOff("grace-period", "0");

        String language = reader.string("language", "en").trim().toLowerCase(Locale.ROOT);
        if (!LANGUAGE_CODE.matcher(language).matches()) {
            reader.problem("language: '" + language + "' is not a language code (such as en or pt_br), using en");
            language = "en";
        }

        return new PaperSettings(
                duration,
                worlds,
                reader.bool("death.set-spectator", true),
                reader.integer("death.kick-delay-ticks", 60, 1, 72_000),
                gameMode,
                reader.bool("fail-closed", true),
                reader.bool("debug", false),
                StorageSettings.read(reader, StorageType.SQLITE,
                        Set.of(StorageType.SQLITE, StorageType.MYSQL), 30, SSL_VERIFY_SINCE),
                LivesSettings.read(reader),
                KillerRewardSettings.read(reader),
                EscalationSettings.read(reader, duration),
                RankSettings.read(reader),
                grace,
                DeathCauseFilter.read(reader),
                CombatLogSettings.read(reader),
                SpectatorSettings.read(reader),
                ReviveSettings.read(reader),
                DisplaySettings.read(reader),
                EffectsSettings.read(reader),
                WebhookSettings.read(reader),
                CommandHookSettings.read(reader),
                AdminGuiSettings.read(reader),
                StatsSettings.read(reader),
                ServiceSettings.read(reader),
                language);
    }
}
