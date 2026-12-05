import { expect, sleep, test } from '@plugwright/runner';
import {
    KICK_DELAY_MS,
    expectJoinRefused,
    expectNotKicked,
    kill,
    sendToNether,
    setPermission,
    waitForGameMode,
    waitForKick,
    run,
} from './support/hcb.js';

test('a death in the Nether of the hardcore world is banned too', async ({ player, server }) => {
    await player.setGameMode('survival');
    await sendToNether(server, player);

    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
    await kill(server, player);
    await expect(server).toHaveReceivedMessage(`${player.username} died in world_nether`, { timeout: 10_000 });
    await expect(await kicked).toContain('You died in hardcore mode');
    await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');
});

test('players with hardcoreban.bypass are not banned', async ({ player, server }) => {
    await player.setGameMode('survival');
    await setPermission(server, player, 'hardcoreban.bypass', true);

    const since = player.getMessageBufferIndex();
    await kill(server, player);
    await expectNotKicked(player, KICK_DELAY_MS + 3_000);
    await expect(player).not.toHaveReceivedMessage('You died in hardcore mode', { since });
    await expect(player.bot.game.gameMode).toBe('survival');
    await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
});

test('operators are not exempt: hardcoreban.bypass is never given by default', async ({ player, server }) => {
    await player.makeOp();
    await player.setGameMode('survival');
    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
    await kill(server, player);
    await expect(await kicked).toContain('You died in hardcore mode');
    await server.execute(`minecraft:deop ${player.username}`);
});

test('staff in spectator mode are not switched to survival when they join', async ({ player, server }) => {
    await player.setGameMode('spectator');
    await player.rejoin({ timeout: 20_000 });
    await waitForGameMode(player, 'spectator');

    // Restoring happens during the join; give it a moment to (wrongly) happen.
    await sleep(3_000);
    await expect(player.bot.game.gameMode).toBe('spectator');
    await expect(player).not.toHaveReceivedMessage('Your gamemode has been set');
    const where = await run(server, `hcbe2e where ${player.username}`);
    await expect(where).toContain('spectator');
});
