import { expect, sleep, test } from '@plugwright/runner';
import { FEATURES, expectJoinRefused, setLives } from './support/hcb.js';

test('combat log: leaving right after a mob hit counts as a death and bans', FEATURES, async ({ player, server }) => {
    const name = player.username;
    await player.setGameMode('survival');
    await setLives(server, player, 1);
    await server.execute(`minecraft:execute at ${name} run summon minecraft:zombie ~3 ~ ~ `
        + '{NoAI:1b,Silent:1b,PersistenceRequired:1b,DeathLootTable:"minecraft:empty",Tags:["hcbe2e"]}');
    try {
        // A player whose client has not reported itself loaded cannot be hurt; hit until it lands.
        let tagged = false;
        const onMessage = (message: unknown) => {
            if (String(message).includes('You are in combat!')) {
                tagged = true;
            }
        };
        player.bot.on('message', onMessage);
        try {
            for (let attempt = 0; attempt < 10 && !tagged; attempt++) {
                await server.execute(`minecraft:damage ${name} 1 minecraft:mob_attack by `
                    + '@e[type=minecraft:zombie,tag=hcbe2e,limit=1]');
                for (let i = 0; i < 10 && !tagged; i++) {
                    await sleep(100);
                }
            }
        } finally {
            player.bot.removeListener('message', onMessage);
        }
        await expect(tagged).toBe(true);

        player.bot.quit();
        await expect(server).toHaveReceivedMessage(`${name} left while in combat in world`, { timeout: 10_000 });
        await expect(await expectJoinRefused(player)).toContain('still banned from hardcore mode');
    } finally {
        await server.execute('minecraft:kill @e[type=minecraft:zombie,tag=hcbe2e]');
    }
});
