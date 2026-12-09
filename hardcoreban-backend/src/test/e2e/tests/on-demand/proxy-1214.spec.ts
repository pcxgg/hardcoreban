import { expect, joinViaProxy, poll, proxyOf, sleep, test } from '@plugwright/runner';
import type { PlayerWrapper } from '@plugwright/runner';

// Proxy specs on 1.21.4 behind Velocity with legacy forwarding (plugwright test kit), run by
// ./gradlew :hardcoreban-backend:plugwrightTestProxy -Pe2eJava21Home=<JDK 21> -Pspigot1214Jar=<jar>:
// hardcore (Spigot 1.21.4) is first in the try order, then a lobby (Paper 1.21.4, no HardcoreBan)
// and hardcore2 (Paper 1.21.4), on one throwaway MariaDB with the Velocity plugin, whose config
// sets redirect-server: "lobby" (see the proxy section of build.gradle). Bots speak 1.21.4.
const PROXY = { environments: ['proxyVelocity1214'], timeoutMs: 150_000 };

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

/** Disconnects the bot from the proxy and waits until it is gone. */
async function leave(player: PlayerWrapper): Promise<void> {
    const ended = new Promise<void>(resolve => player.bot.once('end', () => resolve()));
    player.bot.quit();
    await ended;
}

test('Spigot 1.21.4 and Paper 1.21.4 run HardcoreBan on the shared MariaDB behind Velocity', PROXY, async ctx => {
    for (const backend of ['hardcore', 'hardcore2']) {
        const info = await onBackend(ctx, backend, 'hcb info');
        await expect(info).toContain('Storage: MySQL/MariaDB (plugwright@127.0.0.1:');
        await expect(info).toContain('(connected)');
    }
    await expect(await onBackend(ctx, 'hardcore', 'version')).toContain('Spigot');
    await expect(await onBackend(ctx, 'hardcore', 'version')).toContain('1.21.4');
    const status = await proxyCommand(ctx, 'status', /Connected: true, ban list current/);
    await expect(status).toContain('Storage: MySQL/MariaDB (plugwright@127.0.0.1:');
    await expect(status).toMatch(/Hardcore servers: (hardcore, hardcore2|hardcore2, hardcore)\b/);
});

test('a player who is not banned lands on the Spigot hardcore server and reaches the others', PROXY, async ctx => {
    const proxy = proxyOf(ctx);
    const { player, backend } = await joinViaProxy(ctx);
    // Legacy forwarding works: the Spigot server let the bot in.
    await expect(backend).toBe('hardcore');
    await proxy.switchServer(player, 'hardcore2');
    await proxy.expectOn(player, 'hardcore2');
    await proxy.switchServer(player, 'lobby');
    await proxy.expectOn(player, 'lobby');
    await proxy.switchServer(player, 'hardcore');
    await proxy.expectOn(player, 'hardcore');
});

test('redirect-server: a banned player joining is sent to the lobby with the time left, refused from there, '
    + 'and let through once the ban is lifted', PROXY, async ctx => {
    const proxy = proxyOf(ctx);
    const first = await joinViaProxy(ctx);
    const name = first.player.username;
    // Landed on hardcore (Spigot), which put the player into the shared database.
    await expect(first.backend).toBe('hardcore');
    await leave(first.player);

    // Banned on hardcore2 (Paper 1.21.4) while offline: written to the shared database, read by
    // the proxy on its next refresh.
    await onBackend(ctx, 'hardcore2', `hcb ban ${name} 1h e2e redirect`);
    await proxyCommand(ctx, `check ${name}`, new RegExp(`${name} is banned for`));

    // Joining again: the proxy sends the player to hardcore first, and HardcoreBan sends them
    // to the redirect-server instead, saying why.
    const { player, backend } = await joinViaProxy(ctx, { username: name });
    await expect(backend).toBe('lobby');
    await expect(player).toHaveReceivedMessage('so you were sent to lobby', { timeout: 15_000 });

    // Already on the redirect-server: a move to either hardcore server is refused, with the
    // banned message, and the player stays in the lobby.
    for (const target of ['hardcore', 'hardcore2']) {
        const since = player.getMessageBufferIndex();
        player.chat(`/server ${target}`);
        await expect(player).toHaveReceivedMessage('You cannot connect to the hardcore server for',
            { since, timeout: 15_000 });
        await sleep(2_000);
        await expect(await proxy.whereIs(player)).toBe('lobby');
    }

    // Lifted on the Spigot server: the proxy lets the player through after its next refresh.
    await onBackend(ctx, 'hardcore', `hcb unban ${name} e2e`);
    await proxyCommand(ctx, `check ${name}`, new RegExp(`${name} is not banned`));
    await proxy.switchServer(player, 'hardcore');
    await proxy.expectOn(player, 'hardcore');
});
