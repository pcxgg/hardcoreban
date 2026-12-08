import { expect, expectNoFuzzFindings, fuzzMenus, test } from '@plugwright/runner';
import { EXPECTED_GAINS, MENU_ENTRIES, NEVER_CLICK, prepareMenus } from '../support/hcb.js';

// The GUI fuzzer (plugwright test kit), run by ./gradlew :hardcoreban-backend:e2eFuzz: every slot
// of every menu the crawler reaches from /hcb gui (the list of bans and each ban's menu, with the
// two bans of MENU_BANS in it), with every click a client can send (left, right, shift, middle,
// drop, ctrl-drop, number keys, offhand swap, double click, drags, outside the window, closing
// mid-action), with an item on the cursor and in the inventory, then seeded random sequences.
// After each action it compares everything the bot could have gained with the baseline, item by
// item with their complete data. No HardcoreBan menu gives anything (EXPECTED_GAINS is empty), so
// any gained, moved or swallowed item is a finding, reported with its clicks and a replay spec
// (build/reports/plugwright/kit/<environment>/fuzz-replays/). The menus cancel every click in
// either half of the view, so the fuzzer reports the cursor variants as skipped.
// Time per environment: kit { fuzzBudgetSeconds } in build.gradle, or -Pplugwright.fuzzBudget.

test('no click sequence takes an item out of a menu or puts one in', { timeoutMs: 20 * 60_000 },
    async ({ player, server }) => {
        const liftMenuBans = await prepareMenus(server, player);
        try {
            const report = await fuzzMenus({ player, server },
                { entries: MENU_ENTRIES, neverClick: NEVER_CLICK, expectedGains: EXPECTED_GAINS });
            await expect(report.menus.length).toBeGreaterThan(0);
            expectNoFuzzFindings(report);
            const unfinished = report.menus.filter(menu => !menu.complete).map(menu => menu.title);
            if (unfinished.length > 0) {
                console.warn(`GUI fuzzer: the time budget ran out before it finished ${unfinished.join(', ')}; `
                    + 'raise -Pplugwright.fuzzBudget for full coverage');
            }
        } finally {
            await liftMenuBans();
        }
    });
