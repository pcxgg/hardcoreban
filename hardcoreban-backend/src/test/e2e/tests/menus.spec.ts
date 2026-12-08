import { crawlMenus, expect, expectMenuMapToMatchSnapshot, test } from '@plugwright/runner';
import { MENU_BANS, MENU_ENTRIES, NEVER_CLICK, prepareMenus, stableMenuMap } from './support/hcb.js';

// The menu crawler (plugwright test kit): opens /hcb gui with two bans in it (MENU_BANS: one
// that ends, one permanent), clicks each slot of every menu it reaches, and compares the map
// (titles, sizes, every slot's item, name, lore and where a click leads) with the committed
// snapshot src/test/e2e/snapshots/menus.menu.json. Pardon is never clicked (NEVER_CLICK). The
// shorten and extend buttons are, and their effect (the ban menu redrawn with the new time) is
// part of the map. A missing snapshot fails the test: read the run's own map
// (build/reports/plugwright/kit/<environment>/menus.menu.txt), then create the snapshot by
// rerunning with -Pplugwright.updateSnapshots, and commit it. The same switch rewrites it after
// an intended change to a menu.

test('the menu map matches the committed snapshot', { timeoutMs: 180_000 }, async ({ player, server }) => {
    const liftMenuBans = await prepareMenus(server, player);
    try {
        const map = await crawlMenus({ player, server }, { entries: MENU_ENTRIES, neverClick: NEVER_CLICK });
        await expect(map.menus.length).toBeGreaterThan(MENU_BANS.length);
        expectMenuMapToMatchSnapshot(server, 'menus', stableMenuMap(map, [player.username]));
    } finally {
        await liftMenuBans();
    }
});
