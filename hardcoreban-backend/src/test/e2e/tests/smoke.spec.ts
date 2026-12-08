import { expect, test } from '@plugwright/runner';
import { PLATFORMS, expectJoinRefused, kill, KICK_DELAY_MS, run, waitForGameMode, waitForKick } from './support/hcb.js';

// The smoke suite: what must work on every server HardcoreBan supports. It runs in the core
// environments and on every row of the version matrix (./gradlew :hardcoreban-backend:e2eMatrix,
// Paper 1.21.1 to 26.3, Folia 1.21.4 to 26.3, Spigot 1.21.1 to 26.3), so nothing here may name
// an environment: the platform comes from the environment's config (server.platform).

test('the plugin is enabled and /hcb info names the platform the server runs', async ({ server }) => {
    const platform = server.platform;
    if (!platform || !(platform in PLATFORMS)) {
        throw new Error(`no platform known for this environment: ${platform}`);
    }
    const info = await run(server, 'hcb info');
    await expect(info).toContain('HardcoreBan ');
    await expect(info).toContain(` on ${PLATFORMS[platform]}`);
    await expect(info).toContain('Storage: SQLite (bans.db) (connected)');
});

test('a death in the hardcore world bans, kicks and refuses the player until an admin unbans them',
    async ({ player, server }) => {
        await player.setGameMode('survival');
        const kicked = waitForKick(player, KICK_DELAY_MS + 15_000);
        await kill(server, player);
        await expect(await kicked).toContain('You died in hardcore mode');
        await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');

        await run(server, `hcb unban ${player.username} e2e`);
        await expect(server).toHaveReceivedMessage(`lifted the hardcore ban of ${player.username}`, { timeout: 10_000 });
        await player.rejoin({ timeout: 20_000 });
        await waitForGameMode(player, 'survival');
    });
