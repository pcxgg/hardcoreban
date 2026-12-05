import { expect, test } from '@plugwright/runner';
import {
    FEATURES,
    KICK_DELAY_MS,
    expectJoinRefused,
    expectNotKicked,
    kill,
    run,
    waitForGameMode,
    waitForKick,
} from './support/hcb.js';

test('lives: a death costs a life without a ban, and the last life bans', FEATURES, async ({ player, server }) => {
    await player.setGameMode('survival');
    await expect(await run(server, `hcb lives ${player.username}`)).toContain('has 2 of 2 lives');

    const since = player.getMessageBufferIndex();
    await kill(server, player);
    await expect(player).toHaveReceivedMessage('You lost a life! This is your last life', { timeout: 10_000, since });
    await expectNotKicked(player, KICK_DELAY_MS + 2_000);
    await waitForGameMode(player, 'survival');
    await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
    await expect(await run(server, `hcb lives ${player.username}`)).toContain('has 1 of 2 lives');

    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
    await kill(server, player);
    await expect(await kicked).toContain('You died in hardcore mode');
    await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');
    // The ban gave the starting lives back.
    await expect(await run(server, `hcb lives ${player.username}`)).toContain('has 2 of 2 lives');

    await run(server, `hcb unban ${player.username} e2e`);
});
