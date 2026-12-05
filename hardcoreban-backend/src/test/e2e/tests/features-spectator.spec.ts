import { expect, sleep, test } from '@plugwright/runner';
import {
    BAN_SECONDS,
    FEATURES,
    KICK_DELAY_MS,
    expectNotKicked,
    kill,
    run,
    setConfig,
    setLives,
    waitForGameMode,
} from './support/hcb.js';

test('spectator mode: the player stays online as a spectator, also across a relog, until the time is up',
    FEATURES, async ({ player, server }) => {
        await setConfig(server, 'spectator-mode.enabled', 'true');
        try {
            await player.setGameMode('survival');
            await setLives(server, player, 1);

            const diedAt = await kill(server, player);
            await expect(player).toHaveReceivedMessage('You died in hardcore mode! You are a spectator for',
                { timeout: 10_000 });
            await waitForGameMode(player, 'spectator');
            await expectNotKicked(player, KICK_DELAY_MS + 2_000);
            await expect(await run(server, `hcb check ${player.username}`)).toContain('(death, spectator');

            await player.rejoin({ timeout: 20_000 });
            await waitForGameMode(player, 'spectator');
            await expect(player).toHaveReceivedMessage('You are a hardcore spectator for another', { timeout: 10_000 });

            // The end of the time puts the player back into the game, online.
            const left = diedAt + BAN_SECONDS * 1000 - Date.now();
            if (left > 0) {
                await sleep(left);
            }
            await waitForGameMode(player, 'survival', 10_000);
            await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
        } finally {
            await setConfig(server, 'spectator-mode.enabled', 'false');
        }
    });
