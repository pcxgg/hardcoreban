import { createHash } from 'node:crypto';
import { poll, sleep } from '@plugwright/runner';
import type { ExpectedGain, NeverClick, PlayerWrapper, ServerWrapper } from '@plugwright/runner';

// Shared helpers for the HardcoreBan specs. The server is configured by the plugwright block
// in hardcoreban-backend/build.gradle: hardcore world "world" (with its Nether and End),
// ban-duration 15s, kick 60 ticks (3 s) after death, SQLite storage, debug logging.

/** The configured death-ban length. */
export const BAN_SECONDS = 15;
/** death.kick-delay-ticks (60) in milliseconds. */
export const KICK_DELAY_MS = 3_000;

/** Flattens a kick reason (JSON text, an NBT component or plain text) to searchable text. */
export function reasonText(reason: unknown): string {
    return typeof reason === 'string' ? reason : JSON.stringify(reason);
}

/** Resolves with the kick reason of the player's current connection. */
export function waitForKick(player: PlayerWrapper, timeoutMs: number): Promise<string> {
    const bot = player.bot;
    return new Promise<string>((resolve, reject) => {
        const timer = setTimeout(() => {
            cleanup();
            reject(new Error(`${player.username} was not kicked within ${timeoutMs} ms`));
        }, timeoutMs);
        const onKicked = (reason: unknown) => {
            cleanup();
            resolve(reasonText(reason));
        };
        const cleanup = () => {
            clearTimeout(timer);
            bot.removeListener('kicked', onKicked);
        };
        bot.on('kicked', onKicked);
    });
}

/** Fails if the player is kicked within `ms`. */
export async function expectNotKicked(player: PlayerWrapper, ms: number): Promise<void> {
    let kicked: string | null = null;
    const bot = player.bot;
    const onKicked = (reason: unknown) => { kicked = reasonText(reason); };
    bot.on('kicked', onKicked);
    try {
        await sleep(ms);
    } finally {
        bot.removeListener('kicked', onKicked);
    }
    if (kicked !== null) {
        throw new Error(`${player.username} was kicked: ${kicked}`);
    }
}

/**
 * Kills the player with the vanilla /kill (a death in whatever world they are in). A player
 * whose client has not reported itself loaded yet (just joined, or just changed dimension)
 * cannot be damaged, so the kill is repeated until the client sees its death.
 *
 * Resolves with the time (Date.now()) at which the client saw the death. That is when the death
 * actually landed, which can be seconds after the first /kill; the server's own death time is a
 * little earlier still, so timing a ban from this value never cuts it short.
 */
export async function kill(server: ServerWrapper, player: PlayerWrapper): Promise<number> {
    const bot = player.bot;
    let died = false;
    let diedAt = 0;
    const onDeath = () => {
        if (!died) {
            died = true;
            diedAt = Date.now();
        }
    };
    bot.on('death', onDeath);
    try {
        for (let attempt = 0; attempt < 10 && !died; attempt++) {
            await server.execute(`minecraft:kill ${player.username}`);
            for (let i = 0; i < 10 && !died; i++) {
                await sleep(100);
            }
        }
    } finally {
        bot.removeListener('death', onDeath);
    }
    if (!died) {
        throw new Error(`${player.username} did not die from /kill`);
    }
    return diedAt;
}

/** Sends the player to the Nether's roof-free middle, above the lava sea. */
export async function sendToNether(server: ServerWrapper, player: PlayerWrapper): Promise<void> {
    await server.execute(`minecraft:execute in minecraft:the_nether run tp ${player.username} 0 100 0`);
    await poll(async () => {
        const where = await server.execute(`hcbe2e where ${player.username}`);
        return where.includes('_nether') ? true : undefined;
    }, { timeout: 10_000, message: `${player.username} did not arrive in the Nether` });
    // The client must have switched dimension too, or the kill can land mid-transfer.
    await poll(() => (String(player.bot.game?.dimension ?? '').includes('nether') ? true : undefined), {
        timeout: 10_000,
        message: () => `${player.username}'s client is in ${player.bot.game?.dimension}`,
    });
}

/** Runs a console command and returns its reply without legacy colour codes. */
export async function run(server: ServerWrapper, command: string): Promise<string> {
    return (await server.execute(command)).replace(/\u00a7[0-9a-fk-orx]/gi, '');
}

/** Grants (or revokes) a permission through the e2e helper plugin. */
export async function setPermission(server: ServerWrapper, player: PlayerWrapper, permission: string,
                                    value: boolean): Promise<void> {
    const reply = await server.execute(`hcbe2e perm ${player.username} ${permission} ${value}`);
    if (!reply.includes(`${permission}=${value}`)) {
        throw new Error(`Could not set ${permission}=${value} on ${player.username}: ${reply}`);
    }
}

export async function waitForGameMode(player: PlayerWrapper, mode: string, timeoutMs = 10_000): Promise<void> {
    await poll(() => (player.bot.game?.gameMode === mode ? true : undefined), {
        timeout: timeoutMs,
        message: () => `${player.username} is in ${player.bot.game?.gameMode}, expected ${mode}`,
    });
}

/**
 * Tries to join again and returns the refusal, failing if the join succeeds.
 * `player.rejoin` rejects with "Bot <name> was kicked: <reason>" when the login is refused.
 */
export async function expectJoinRefused(player: PlayerWrapper): Promise<string> {
    const name = player.username;
    try {
        await player.rejoin({ timeout: 15_000 });
    } catch (error) {
        // A refused bot never logs in, so mineflayer never sets its username, and the next
        // rejoin (which reconnects as bot.username) would come back as "Player". Put it back.
        (player.bot as { username: string }).username = name;
        return (error as Error).message;
    }
    throw new Error(`${player.username} was let back in`);
}

/** Dies in the hardcore world, is put into spectator and kicked: the 1.1.x flow. */
export async function dieAndGetKicked(server: ServerWrapper, player: PlayerWrapper): Promise<string> {
    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
    await kill(server, player);
    return kicked;
}

/** The UUID an offline-mode server gives `name` (a version 3 UUID of "OfflinePlayer:<name>"). */
export function offlineUuid(name: string): string {
    const hash = createHash('md5').update(`OfflinePlayer:${name}`, 'utf8').digest();
    hash[6] = (hash[6] & 0x0f) | 0x30;
    hash[8] = (hash[8] & 0x3f) | 0x80;
    const hex = hash.toString('hex');
    return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

// ------------------------------------------------------------------ the features environment

/**
 * Options for a test that only runs in the features environments: a second Paper 26.3 server
 * (plugwrightTestFeatures), Folia 26.3 (plugwrightTestFeaturesFolia) and Spigot 26.3
 * (plugwrightTestFeaturesSpigot), each with lives (2 of 2) and combat logging (mobs included)
 * switched on, and the same 15 s bans ({@link BAN_SECONDS}). The other environments report
 * these tests as skipped.
 */
export const FEATURES = { environments: ['features', 'featuresFolia', 'featuresSpigot'] };

/** Sets a value in HardcoreBan's config.yml through the helper plugin and reloads. */
export async function setConfig(server: ServerWrapper, path: string, value: string): Promise<void> {
    const reply = await server.execute(`hcbe2e config ${path} ${value}`);
    if (!reply.includes(`e2e-config ${path}=${value}`)) {
        throw new Error(`Could not set ${path}=${value}: ${reply}`);
    }
    const reload = await run(server, 'hcb reload');
    if (!reload.includes('HardcoreBan reloaded')) {
        throw new Error(`hcb reload failed: ${reload}`);
    }
}

/** Gives the player exactly `lives` lives (1 = the next death bans). */
export async function setLives(server: ServerWrapper, player: PlayerWrapper, lives: number): Promise<void> {
    const reply = await run(server, `hcb lives ${player.username} set ${lives}`);
    if (!reply.includes(`now has ${lives} of`)) {
        throw new Error(`Could not set the lives of ${player.username}: ${reply}`);
    }
}

/**
 * "<stacks in the inventory> <item on the cursor> dropped=<item entities within 8 blocks>", as
 * the server sees it.
 */
export async function serverInventory(server: ServerWrapper, player: PlayerWrapper): Promise<string> {
    let reply = await run(server, `hcbe2e inv ${player.username}`);
    // On Folia the snapshot is taken on the player's thread and fetched afterwards.
    const pending = reply.match(/e2e-inv-pending (\d+)/);
    if (pending) {
        reply = await poll(async () => {
            const result = await run(server, `hcbe2e invresult ${pending[1]}`);
            return result.includes('e2e-inv-pending') ? undefined : result;
        }, { timeout: 5_000, message: `no inventory snapshot of ${player.username}` });
    }
    const match = reply.match(/e2e-inv \S+ (\d+ \S+ dropped=\d+)/);
    if (!match) {
        throw new Error(`No inventory for ${player.username}: ${reply}`);
    }
    return match[1];
}

// ------------------------------------------------------------------ the platform (test kit)

/** What `/hcb info` names the platform, by the platform the environment runs (`server.platform`). */
export const PLATFORMS: Record<string, string> = { paper: 'Paper', folia: 'Folia', spigot: 'Spigot' };

// ------------------------------------------------------------------ menus (test kit)

/**
 * The commands that open HardcoreBan's menus, for the menu crawler and the GUI fuzzer
 * (menus.spec.ts, on-demand/fuzz.spec.ts): the admin menu of active bans, and from it each ban's
 * menu. The permissions a bot needs for the menu and its buttons.
 */
export const MENU_ENTRIES = ['hcb gui'];
export const MENU_PERMISSIONS = ['hardcoreban.gui', 'hardcoreban.ban', 'hardcoreban.unban', 'hardcoreban.history'];

/**
 * Buttons the crawler and the fuzzer must never click: Pardon lifts the ban the menu shows, after
 * which the menu is gone and the rest of the crawl or fuzz has nothing to work on.
 */
export const NEVER_CLICK: NeverClick[] = [{ menu: 'Ban of ', item: /Pardon/ }];

/** No HardcoreBan menu gives the player anything. */
export const EXPECTED_GAINS: ExpectedGain[] = [];

/**
 * The bans the menus show while they are crawled or fuzzed: one with an end (so its menu has
 * the shorten and extend buttons) and one permanent. Ten years, so a fuzzer that clicks
 * "Shorten by 1d" a few hundred times never ends it.
 */
export const MENU_BANS = [
    { name: 'HcbMenuTimed', duration: '3650d' },
    { name: 'HcbMenuForever', duration: 'permanent' },
];

/**
 * Prepares a server for the menu specs: lifts every other active ban (the list menu shows them
 * all, and earlier specs may have left one running), bans {@link MENU_BANS} afresh, and gives
 * the bot the menu permissions. Returns a function that lifts the menu bans again.
 */
export async function prepareMenus(server: ServerWrapper, player: PlayerWrapper): Promise<() => Promise<void>> {
    for (let attempt = 0; attempt < 5; attempt++) {
        const list = await run(server, 'hcb list');
        const names = [...list.matchAll(/^\s*- (\S+): /gm)].map(match => match[1]);
        if (names.length === 0) {
            break;
        }
        for (const name of names) {
            await run(server, `hcb unban ${name} e2e`);
        }
    }
    for (const ban of MENU_BANS) {
        const reply = await run(server, `hcb ban ${offlineUuid(ban.name)} ${ban.duration} e2e menus`);
        if (!reply.includes('Banned')) {
            throw new Error(`Could not ban ${ban.name}: ${reply}`);
        }
    }
    for (const permission of MENU_PERMISSIONS) {
        await setPermission(server, player, permission, true);
    }
    return async () => {
        for (const ban of MENU_BANS) {
            await run(server, `hcb unban ${offlineUuid(ban.name)} e2e`);
        }
    };
}

/**
 * A menu map with what changes from run to run taken out, so it can be compared with the
 * committed snapshot: each name in `names` (the bots') becomes PLAYER (and its id form `player`),
 * every duration ("3s", "1m 20s", "3649d 23h") becomes T, and every date and time of day
 * ("2026-12-08 16:12", the history's) becomes DATE.
 */
export function stableMenuMap<T>(map: T, names: string[]): T {
    let text = JSON.stringify(map);
    for (const name of names) {
        const id = name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
        text = text.replace(new RegExp(name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'gi'), 'PLAYER');
        if (id) {
            text = text.replace(new RegExp(`\\b${id}\\b`, 'g'), 'player');
        }
    }
    text = text.replace(/\b\d{4}-\d{2}-\d{2} \d{2}:\d{2}(?::\d{2})?\b/g, 'DATE');
    text = text.replace(/\b\d+[smhd](?: \d+[smhd])*\b/g, 'T');
    return JSON.parse(text) as T;
}

// ------------------------------------------------------------------ load and soak (test kit)

/**
 * The player commands of HardcoreBan (permission default true) the load and soak bots run:
 * their own statistics, the top lists, help.
 */
export const LOAD_COMMANDS = ['/hcb stats', '/hcb top', '/hcb help'];
