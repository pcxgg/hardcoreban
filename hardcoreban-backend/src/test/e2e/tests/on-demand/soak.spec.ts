import { loadTimeoutMs, runSoak, test } from '@plugwright/runner';
import { LOAD_COMMANDS } from '../support/hcb.js';

// Soak run (plugwright test kit), run by ./gradlew :hardcoreban-backend:e2eSoak: the load run's
// bots and commands (load.spec.ts) for 30 minutes (-Pplugwright.soakDuration=<seconds>),
// sampled every 30 s after a full GC, ignoring the first minute. A run of 30 minutes or more with
// 20 samples judges the heap trend after GC: a steady climb (above 100 MB/hour, R² 0.5 or more,
// above zero with 95% confidence) fails it as a likely leak, anything else is flat. A shorter
// run checks the thresholds (TPS, tick times, disconnects, bot deaths) and reports the trend as
// INCONCLUSIVE. HardcoreBan keeps every known player and active ban in memory, and its storage
// thread refreshes the cache every 30 s: what a leak would grow.

test('the heap does not keep growing under load', { environments: ['local', 'folia', 'spigot'], timeoutMs: loadTimeoutMs('soak') },
    async ctx => {
        await runSoak(ctx, { commands: LOAD_COMMANDS });
    });
