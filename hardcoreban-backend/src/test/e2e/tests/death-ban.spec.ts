import { expect, sleep, test } from '@plugwright/runner';
import {
    BAN_SECONDS,
    expectJoinRefused,
    kill,
    offlineUuid,
    waitForGameMode,
    waitForKick,
    KICK_DELAY_MS,
    run,
} from './support/hcb.js';

test('a death in the hardcore world: spectator, kick, refused at login, admin unban, back in survival',
    async ({ player, server }) => {
        await player.setGameMode('survival');
        const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
        await kill(server, player);

        await expect(player).toHaveReceivedMessage('You died in hardcore mode! You are banned for', { timeout: 10_000 });
        await waitForGameMode(player, 'spectator');
        await expect(server).toHaveReceivedMessage(`${player.username} died in world`, { timeout: 10_000 });
        await expect(await kicked).toContain('You died in hardcore mode');

        // Refused before joining (AsyncPlayerPreLoginEvent), not kicked after it.
        const refusal = await expectJoinRefused(player);
        await expect(refusal).toContain('still banned from hardcore mode');

        // The player is offline, so a lookup by name is answered asynchronously, after the RCON
        // reply has gone out; the offline UUID is resolved at once.
        const check = await run(server, `hcb check ${offlineUuid(player.username)}`);
        await expect(check).toContain('is banned for');

        await run(server, `hcb unban ${player.username} e2e`);
        await expect(server).toHaveReceivedMessage(`lifted the hardcore ban of ${player.username}`, { timeout: 10_000 });

        await player.rejoin({ timeout: 20_000 });
        // The plugin put them into spectator, so it gives them their game mode back.
        await waitForGameMode(player, 'survival');
        await expect(player).toHaveReceivedMessage('Your gamemode has been set to survival', { timeout: 10_000 });
        await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
    });

test('a death ban runs out on its own', async ({ player, server }) => {
    await player.setGameMode('survival');
    const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
    // The ban runs from the death, which kill() may only land after several attempts.
    const diedAt = await kill(server, player);
    await kicked;

    await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');

    // Wait out the ban (plus the one-second expiry sweep).
    const left = diedAt + BAN_SECONDS * 1000 + 2_000 - Date.now();
    if (left > 0) {
        await sleep(left);
    }
    await player.rejoin({ timeout: 20_000 });
    await waitForGameMode(player, 'survival');
    await expect(player).toHaveReceivedMessage('Your hardcore ban has expired', { timeout: 10_000 });
});

test('an admin ban kicks an online player and a short one expires', async ({ player, server }) => {
    const kicked = waitForKick(player, 15_000);
    const reply = await run(server, `hcb ban ${player.username} 5s testing`);
    await expect(reply).toContain(`Banned ${player.username}`);
    const reason = await kicked;
    await expect(reason).toContain('You have been banned from hardcore mode');
    await expect(reason).toContain('testing');

    await expect(await run(server, 'hcb list')).toContain(player.username);
    await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');

    await sleep(6_000);
    await player.rejoin({ timeout: 20_000 });
    // An admin ban never put the player into spectator, so nothing is reset.
    await waitForGameMode(player, 'survival');
});
