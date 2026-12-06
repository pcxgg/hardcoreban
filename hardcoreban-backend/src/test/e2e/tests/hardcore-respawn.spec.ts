import { expect, poll, sleep, test } from '@plugwright/runner';
import type { PlayerWrapper, ServerWrapper } from '@plugwright/runner';
import {
    BAN_SECONDS,
    KICK_DELAY_MS,
    expectNotKicked,
    kill,
    run,
    setConfig,
    waitForGameMode,
    waitForKick,
} from './support/hcb.js';

// These run on a Paper 26.3 server in vanilla hardcore mode (hardcore=true in server.properties,
// plugwrightTestHardcore). There a respawn puts the player into spectator, so a player who was
// kicked or whose ban ended while still on the death screen must still end up in survival once
// they respawn. The bots normally respawn the moment they die; these hold them on the death
// screen, as a player who does not click "Spectate world" would stay.

const HARDCORE = { environments: ['hardcore'] };

/** Keeps the bot on the death screen until `respawn` is called. */
function holdOnDeathScreen(player: PlayerWrapper): () => void {
    const bot = player.bot;
    const respawn = bot.respawn;
    bot.respawn = () => { };
    return () => {
        bot.respawn = respawn;
        bot.respawn();
    };
}

async function serverGameMode(server: ServerWrapper, player: PlayerWrapper): Promise<string> {
    const where = await run(server, `hcbe2e where ${player.username}`);
    const match = where.match(/e2e-where \S+ \S+ (\S+)/);
    if (!match) {
        throw new Error(`No game mode for ${player.username}: ${where}`);
    }
    return match[1];
}

/** In survival, on the client and the server, and still so a few seconds later. */
async function expectSurvivalToStay(server: ServerWrapper, player: PlayerWrapper): Promise<void> {
    await waitForGameMode(player, 'survival', 10_000);
    await poll(async () => ((await serverGameMode(server, player)) === 'survival' ? true : undefined),
        { timeout: 10_000, message: `${player.username} is not in survival on the server` });
    await sleep(3_000);
    await expect(player.bot.game?.gameMode).toBe('survival');
    await expect(await serverGameMode(server, player)).toBe('survival');
}

/**
 * Dies, stays on the death screen and is kicked there; the ban is then lifted. With
 * set-spectator off the kick can reach the bot before its own death does, so this waits for the
 * kick rather than the death, repeating the /kill while the just-joined player cannot be hurt.
 */
async function kickedOnTheDeathScreen(server: ServerWrapper, player: PlayerWrapper): Promise<void> {
    await player.setGameMode('survival');
    holdOnDeathScreen(player);
    let reason: string | null = null;
    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000).then(r => { reason = r; return r; });
    for (let attempt = 0; attempt < 10 && reason === null; attempt++) {
        await server.execute(`minecraft:kill ${player.username}`);
        for (let i = 0; i < 10 && reason === null && player.bot.health > 0; i++) {
            await sleep(100);
        }
        if (player.bot.health <= 0) {
            break;
        }
    }
    await expect(await kicked).toContain('You died in hardcore mode');
    await run(server, `hcb unban ${player.username} e2e`);
    await expect(server).toHaveReceivedMessage(`lifted the hardcore ban of ${player.username}`, { timeout: 10_000 });
}

test('hardcore=true: kicked on the death screen with set-spectator on, back in survival after the respawn',
    HARDCORE, async ({ player, server }) => {
        await kickedOnTheDeathScreen(server, player);
        // The player comes back dead and respawns (the bot at once); the server's hardcore
        // respawn makes them a spectator, which the plugin must undo.
        await player.rejoin({ timeout: 20_000 });
        await expectSurvivalToStay(server, player);
    });

test('hardcore=true: kicked on the death screen with set-spectator off, back in survival after the respawn',
    HARDCORE, async ({ player, server }) => {
        await setConfig(server, 'death.set-spectator', 'false');
        try {
            await kickedOnTheDeathScreen(server, player);
            await player.rejoin({ timeout: 20_000 });
            await expectSurvivalToStay(server, player);
        } finally {
            await setConfig(server, 'death.set-spectator', 'true');
        }
    });

test('hardcore=true: respawned before the kick, back in survival on the next join', HARDCORE,
    async ({ player, server }) => {
        await player.setGameMode('survival');
        const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
        await kill(server, player);
        await waitForGameMode(player, 'spectator');
        await kicked;
        await run(server, `hcb unban ${player.username} e2e`);
        await expect(server).toHaveReceivedMessage(`lifted the hardcore ban of ${player.username}`,
            { timeout: 10_000 });
        await player.rejoin({ timeout: 20_000 });
        await expectSurvivalToStay(server, player);
    });

test('hardcore=true: a spectator-mode ban that ends on the death screen gives survival at the respawn',
    HARDCORE, async ({ player, server }) => {
        await setConfig(server, 'spectator-mode.enabled', 'true');
        try {
            await player.setGameMode('survival');
            const respawn = holdOnDeathScreen(player);
            const diedAt = await kill(server, player);
            await expect(player).toHaveReceivedMessage('You died in hardcore mode! You are a spectator for',
                { timeout: 10_000 });
            await expectNotKicked(player, KICK_DELAY_MS + 1_000);

            // Wait out the time (plus the one-second expiry sweep) on the death screen.
            const left = diedAt + BAN_SECONDS * 1000 + 2_000 - Date.now();
            if (left > 0) {
                await sleep(left);
            }
            await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
            respawn();
            await expectSurvivalToStay(server, player);
        } finally {
            await setConfig(server, 'spectator-mode.enabled', 'false');
        }
    });
