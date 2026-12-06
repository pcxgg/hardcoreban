import { expect, poll, sleep, test } from '@plugwright/runner';
import type { PlayerWrapper } from '@plugwright/runner';
import {
    BAN_SECONDS,
    FEATURES,
    kill,
    run,
    setConfig,
    setLives,
    waitForGameMode,
} from './support/hcb.js';

// The displays (action bar, boss bar, lives in the player list), on each features server: Paper
// and Folia render them with the server's own Adventure, Spigot with the shaded one.

/** Best-effort plain text of a component as the bot received it (JSON, NBT or ChatMessage). */
function textOf(value: unknown): string {
    if (value == null) {
        return '';
    }
    if (typeof value === 'string') {
        return value;
    }
    let out = '';
    const plain = (value as { toString(): string }).toString();
    if (plain !== '[object Object]') {
        out += plain;
    }
    try {
        out += ' ' + JSON.stringify(value);
    } catch {
        // Circular (a ChatMessage holding its registry): toString() above is enough.
    }
    return out;
}

/**
 * Collects every action bar the player is sent: Paper sends a set_action_bar_text packet,
 * Spigot (through adventure-platform-bukkit) a system chat message shown above the hotbar.
 */
function recordActionBars(player: PlayerWrapper): string[] {
    const seen: string[] = [];
    const client = player.bot._client as unknown as {
        on(event: string, listener: (packet: Record<string, unknown>) => void): void;
    };
    client.on('action_bar', packet => seen.push(textOf(packet.text)));
    client.on('set_action_bar_text', packet => seen.push(textOf(packet.text)));
    client.on('systemChat', packet => {
        if (packet.isActionBar === true || packet.positionId === 2 || packet.overlay === true) {
            seen.push(textOf(packet.formattedMessage ?? packet.content));
        }
    });
    return seen;
}

async function expectActionBar(seen: string[], fragment: string): Promise<void> {
    const from = seen.length;
    await poll(() => (seen.slice(from).some(text => text.includes(fragment)) ? true : undefined), {
        timeout: 10_000,
        message: () => `no action bar with '${fragment}'; last: ${seen.slice(-3).join(' | ')}`,
    });
}

function bossBarTitles(player: PlayerWrapper): string[] {
    const bars = (player.bot as unknown as { bossBars?: Array<{ title: unknown }> }).bossBars ?? [];
    return bars.map(bar => textOf(bar.title));
}

test('displays: the action bar counts lives and the player list shows them', FEATURES,
    async ({ player, server }) => {
        await setConfig(server, 'displays.action-bar.enabled', 'true');
        await setConfig(server, 'effects.lives-prefix.player-list', 'true');
        try {
            await player.setGameMode('survival');
            await setLives(server, player, 2);
            const actionBars = recordActionBars(player);
            await expectActionBar(actionBars, '/2 lives');

            await poll(() => {
                const name = textOf(player.bot.players[player.username]?.displayName);
                return name.includes('2❤') ? true : undefined;
            }, {
                timeout: 10_000,
                message: () => `player list name is ${textOf(player.bot.players[player.username]?.displayName)}`,
            });

            await setLives(server, player, 1);
            await expectActionBar(actionBars, 'Last life!');

            // Switched off by the player: no more action bars.
            await player.bot.chat('/hcb display actionbar off');
            await expect(player).toHaveReceivedMessage('Your action bar is now off.', { timeout: 10_000 });
            await sleep(1_500);
            const after = actionBars.length;
            await sleep(3_000);
            await expect(actionBars.slice(after).filter(text => text.includes('lives') || text.includes('Last life'))
                .length).toBe(0);
            await player.bot.chat('/hcb display actionbar on');
            await expect(player).toHaveReceivedMessage('Your action bar is now on.', { timeout: 10_000 });
        } finally {
            await setConfig(server, 'displays.action-bar.enabled', 'false');
            await setConfig(server, 'effects.lives-prefix.player-list', 'false');
        }
    });

test('displays: a spectator-mode ban counts down in a boss bar, which goes once the player is back',
    FEATURES, async ({ player, server }) => {
        await setConfig(server, 'displays.boss-bar.enabled', 'true');
        await setConfig(server, 'spectator-mode.enabled', 'true');
        try {
            await player.setGameMode('survival');
            await setLives(server, player, 1);
            const diedAt = await kill(server, player);
            await waitForGameMode(player, 'spectator');
            await poll(() => (bossBarTitles(player).some(title => title.includes('Spectating')) ? true : undefined), {
                timeout: 10_000,
                message: () => `boss bars: ${bossBarTitles(player).join(' | ') || 'none'}`,
            });

            const left = diedAt + BAN_SECONDS * 1000 - Date.now();
            if (left > 0) {
                await sleep(left);
            }
            await waitForGameMode(player, 'survival', 10_000);
            await expect(await run(server, `hcb check ${player.username}`)).toContain('is not banned');
            await poll(() => (bossBarTitles(player).some(title => title.includes('Spectating')) ? undefined : true), {
                timeout: 10_000,
                message: () => `boss bar still shown: ${bossBarTitles(player).join(' | ')}`,
            });
        } finally {
            await setConfig(server, 'spectator-mode.enabled', 'false');
            await setConfig(server, 'displays.boss-bar.enabled', 'false');
        }
    });
