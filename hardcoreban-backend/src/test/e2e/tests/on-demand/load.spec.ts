import { loadTimeoutMs, runLoad, test } from '@plugwright/runner';
import { LOAD_COMMANDS } from '../support/hcb.js';

// Load run (plugwright test kit), run by ./gradlew :hardcoreban-backend:e2eLoad: 25 bots
// (-Pplugwright.loadBots) join (each join loads and caches the player's HardcoreBan record and
// writes it back), are parked on a walled platform high above the spawn and made invulnerable,
// and walk, look around, switch slots and run the commands players use most for 2 minutes
// (-Pplugwright.loadDuration=<seconds>), while the PlugwrightKit helper samples tick rate, tick
// times (average and p95), heap and threads. It fails on the thresholds (at least 18 TPS, average
// tick under 50 ms, p95 under 100 ms, no disconnect, no bot death: a death in the hardcore world
// would ban the bot) and reports to build/reports/plugwright/kit/<environment>/load.md and the
// run's Markdown summary.

test('the bots keep the server healthy', { environments: ['local', 'folia', 'spigot'], timeoutMs: loadTimeoutMs('load') },
    async ctx => {
        await runLoad(ctx, { commands: LOAD_COMMANDS });
    });
