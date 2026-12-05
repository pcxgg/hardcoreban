import { expect, sleep, test } from '@plugwright/runner';
import { FEATURES, offlineUuid, run, serverInventory, setPermission } from './support/hcb.js';

/** Resolves with the next window the server opens for the bot. */
function nextWindow(bot: any, timeoutMs: number): Promise<any> {
    return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
            bot.removeListener('windowOpen', onOpen);
            reject(new Error(`no window opened within ${timeoutMs} ms`));
        }, timeoutMs);
        const onOpen = (window: unknown) => {
            clearTimeout(timer);
            resolve(window);
        };
        bot.once('windowOpen', onOpen);
    });
}

test('the ban menu is extraction-proof', FEATURES, async ({ player, server }) => {
    const ghost = offlineUuid('HcbGhost');
    await expect(await run(server, `hcb ban ${ghost} 1h e2e`)).toContain('Banned');
    try {
        await player.setGameMode('survival');
        await server.execute(`minecraft:clear ${player.username}`);
        await setPermission(server, player, 'hardcoreban.gui', true);
        const bot = player.bot as any;

        let opened = nextWindow(bot, 10_000);
        player.chat('/hcb gui');
        const list = await opened;
        const banSlot = list.slots.findIndex((item: any, slot: number) => slot < 45 && item != null);
        await expect(banSlot >= 0).toBe(true);

        // A click on a ban opens its menu; the head in slot 4 there does nothing when clicked.
        opened = nextWindow(bot, 10_000);
        await bot.clickWindow(banSlot, 0, 0);
        const menu = await opened;
        await expect(menu.slots[4] != null).toBe(true);
        const playerSlot = menu.inventoryStart;

        // Every way of taking the item: pick up and put down, shift-click, hotbar swap, drop.
        const attempts: [number, number, number][] = [
            [4, 0, 0], [playerSlot, 0, 0],
            [4, 0, 1],
            [4, 0, 2],
            [4, 1, 4],
        ];
        let sent = 0;
        for (const [slot, button, mode] of attempts) {
            try {
                await bot.clickWindow(slot, button, mode);
                sent++;
            } catch (error) {
                console.log(`click ${slot}/${button}/${mode} not sent: ${(error as Error).message}`);
            }
            await sleep(300);
        }
        await expect(sent >= 3).toBe(true);
        bot.closeWindow(bot.currentWindow ?? menu);
        await sleep(1_000);

        // Nothing in the inventory, nothing on the cursor, nothing dropped at the player's feet.
        await expect(await serverInventory(server, player)).toBe('0 air dropped=0');
    } finally {
        await run(server, `hcb unban ${ghost}`);
    }
});
