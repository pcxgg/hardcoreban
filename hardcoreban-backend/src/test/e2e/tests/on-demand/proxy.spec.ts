import { expect, joinViaProxy, poll, proxyOf, sleep, test } from '@plugwright/runner';

// Proxy specs (plugwright test kit), run by ./gradlew :hardcoreban-backend:plugwrightTestProxy: a
// real Velocity in front of a lobby (Paper, no HardcoreBan) and two hardcore servers with
// HardcoreBan, hardcore (Folia) and hardcore2 (Paper), all on one throwaway MariaDB with the
// Velocity plugin (see the proxy section of build.gradle). The hardcore servers issue bans and
// write them; the Velocity jar reads them over its own shaded MySQL driver and keeps banned
// players off both hardcore servers, which its config lists.
const PROXY = { environments: ['proxyVelocity'], timeoutMs: 120_000 };

type Ctx = Parameters<typeof proxyOf>[0];

const plain = (text: string): string => text.replace(/§[0-9a-fk-orx]/gi, '');

/** Runs a command on a backend's console; returns its reply without colour codes. */
async function onBackend(ctx: Ctx, backend: string, command: string): Promise<string> {
    return plain(await proxyOf(ctx).backend(backend).execute(command));
}

/** Runs `/vhardcoreban <args>` on the proxy console until its output matches; returns it. */
async function proxyCommand(ctx: Ctx, args: string, expected: RegExp): Promise<string> {
    const proxy = proxyOf(ctx);
    let last = '';
    return poll(async () => {
        last = plain(await proxy.execute(`vhardcoreban ${args}`, { quietMs: 500, timeoutMs: 5_000 }));
        return expected.test(last) ? last : undefined;
    }, { timeout: 40_000, interval: 1_000, message: () => `vhardcoreban ${args} never printed ${expected}; last output:\n${last}` });
}

test('both hardcore servers and the Velocity plugin run on the shared MariaDB', PROXY, async ctx => {
    for (const backend of ['hardcore', 'hardcore2']) {
        const info = await onBackend(ctx, backend, 'hcb info');
        await expect(info).toContain('Storage: MySQL/MariaDB (plugwright@127.0.0.1:');
        await expect(info).toContain('(connected)');
    }
    const status = await proxyCommand(ctx, 'status', /Connected: true, ban list current/);
    await expect(status).toContain('Storage: MySQL/MariaDB (plugwright@127.0.0.1:');
    // The proxy keeps the list as a set, so in no particular order.
    await expect(status).toMatch(/Hardcore servers: (hardcore, hardcore2|hardcore2, hardcore)\b/);
});

test('a player who is not banned reaches both hardcore servers through the proxy', PROXY, async ctx => {
    const proxy = proxyOf(ctx);
    const { player, backend } = await joinViaProxy(ctx);
    await expect(backend).toBe('lobby');
    await proxy.switchServer(player, 'hardcore');
    await proxy.expectOn(player, 'hardcore');
    await proxy.switchServer(player, 'hardcore2');
    await proxy.expectOn(player, 'hardcore2');
    await proxy.switchServer(player, 'lobby');
    await proxy.expectOn(player, 'lobby');
});

test('the proxy refuses a banned player both hardcore servers, with the time left, until the ban is lifted',
    PROXY, async ctx => {
        const proxy = proxyOf(ctx);
        const { player } = await joinViaProxy(ctx);
        await proxy.expectOn(player, 'lobby');
        // A visit to hardcore2 puts the player into the shared database, so it knows the name.
        await proxy.switchServer(player, 'hardcore2');
        await proxy.expectOn(player, 'hardcore2');
        await proxy.switchServer(player, 'lobby');
        await proxy.expectOn(player, 'lobby');

        // Banned on hardcore2 while in the lobby (offline there, so the name is looked up and the
        // ban issued after the console's reply): hardcore2 writes the ban to the shared database
        // and the proxy reads it on its next refresh (every 10 s).
        await onBackend(ctx, 'hardcore2', `hcb ban ${player.username} 1h e2e proxy`);
        await proxyCommand(ctx, `check ${player.username}`, new RegExp(`${player.username} is banned for`));

        // Refused by the proxy itself, with its own message: the bot never leaves the lobby,
        // for the server that issued the ban and for the other one alike.
        for (const target of ['hardcore', 'hardcore2']) {
            const since = player.getMessageBufferIndex();
            player.chat(`/server ${target}`);
            await expect(player).toHaveReceivedMessage('You cannot connect to the hardcore server for',
                { since, timeout: 15_000 });
            await sleep(2_000);
            await expect(await proxy.whereIs(player)).toBe('lobby');
        }

        // Lifted on the other hardcore server: the proxy lets the player through after its next
        // refresh.
        await onBackend(ctx, 'hardcore', `hcb unban ${player.username} e2e`);
        await proxyCommand(ctx, `check ${player.username}`, new RegExp(`${player.username} is not banned`));
        await proxy.switchServer(player, 'hardcore');
        await proxy.expectOn(player, 'hardcore');
    });
