import { expect, test } from '@plugwright/runner';
import {
    FEATURES,
    KICK_DELAY_MS,
    expectJoinRefused,
    kill,
    offlineUuid,
    run,
    setLives,
    waitForGameMode,
    waitForKick,
} from './support/hcb.js';

test('/hcb revive lifts a death ban and lets the player back in', FEATURES, async ({ player, server }) => {
    await player.setGameMode('survival');
    await setLives(server, player, 1);
    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
    await kill(server, player);
    await expect(await kicked).toContain('You died in hardcore mode');
    await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');

    // The player is offline; their UUID is resolved without a database lookup.
    const reply = await run(server, `hcb revive ${offlineUuid(player.username)} e2e`);
    await expect(reply).toContain(`Revived ${player.username}`);
    await expect(server).toHaveReceivedMessage(`revived ${player.username} (e2e)`, { timeout: 10_000 });

    await player.rejoin({ timeout: 20_000 });
    await waitForGameMode(player, 'survival');
    await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
});
