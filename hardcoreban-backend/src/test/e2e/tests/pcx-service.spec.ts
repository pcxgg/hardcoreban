import { createHash } from 'node:crypto';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { expect, poll, test } from '@plugwright/runner';
import { run, setPermission } from './support/hcb.js';

// The PCX service client on a real server. The server JVM points it at a local port (see
// e2eJvmArgs in hardcoreban-backend/build.gradle) where nothing listens, so its start-up check
// already failed quietly; this spec answers on that port while it runs.

const RECORD = JSON.stringify({
    name: 'HardcoreBan',
    latest: '99.0.0',
    latest_url: 'https://example.org/get',
    announcements: [],
    compatibility: { minecraft: {} },
    unsafe_versions: [],
    changelog: [
        { version: '99.0.0', date: '2026-12-24', notes: ['Everything is faster.'] },
        { version: '98.0.0', date: '2026-12-01', notes: ['First.'] },
    ],
});
const PORTUGUESE = 'list-empty: "<yellow>Ninguém está banido."\n';

interface Seen {
    method: string;
    path: string;
    userAgent: string;
    body: string;
}

function answer(seen: Seen[]) {
    return (request: IncomingMessage, response: ServerResponse) => {
        let body = '';
        request.setEncoding('utf8');
        request.on('data', chunk => { body += chunk; });
        request.on('end', () => {
            const path = new URL(request.url ?? '/', 'http://stand-in').pathname;
            seen.push({ method: request.method ?? '', path, userAgent: request.headers['user-agent'] ?? '', body });
            if (request.method === 'GET' && path === '/v1/plugins/hardcoreban') {
                response.writeHead(200, { 'Content-Type': 'application/json' }).end(RECORD);
            } else if (request.method === 'GET' && path === '/v1/plugins/hardcoreban/translations/pt_br') {
                response.writeHead(200, {
                    'Content-Type': 'text/yaml; charset=utf-8',
                    'X-Pcx-Sha256': createHash('sha256').update(PORTUGUESE, 'utf8').digest('hex'),
                }).end(PORTUGUESE);
            } else if (request.method === 'POST' && path === '/v1/reports') {
                response.writeHead(201, { 'Content-Type': 'application/json' })
                    .end(JSON.stringify({ id: 'e2e', url: 'https://paste.example/e2e', expires: 'never' }));
            } else {
                response.writeHead(404, { 'Content-Type': 'application/json' })
                    .end('{"error":{"code":"not_found","message":"no","requestId":"e2e"}}');
            }
        });
    };
}

async function listen(port: number, seen: Seen[]): Promise<Server> {
    const server = createServer(answer(seen));
    await new Promise<void>((resolve, reject) => {
        server.once('error', reject);
        server.listen(port, '127.0.0.1', () => resolve());
    });
    return server;
}

test('the PCX service: changelog, a translation and a confirmed report reach a stand-in, and nothing else is sent',
    async ({ player, server }) => {
        const property = await run(server, 'hcbe2e prop hardcoreban.service.url');
        const url = /e2e-prop hardcoreban\.service\.url=(http:\/\/127\.0\.0\.1:(\d+))/.exec(property);
        if (url === null) {
            throw new Error(`The server does not say where the PCX service is: ${property}`);
        }
        const version = /HardcoreBan (\S+) on /.exec(await run(server, 'hcb info'))?.[1];
        const seen: Seen[] = [];
        const standIn = await listen(Number(url[2]), seen);
        try {
            for (const permission of ['hardcoreban.changelog', 'hardcoreban.language', 'hardcoreban.report']) {
                await setPermission(server, player, permission, true);
            }

            // Nothing was known yet (the start-up check found nobody listening), so it asks now.
            await player.bot.chat('/hcb changelog');
            await expect(player).toHaveReceivedMessage('HardcoreBan releases (this server runs', { timeout: 10_000 });
            await expect(player).toHaveReceivedMessage('99.0.0 2026-12-24', { timeout: 10_000 });
            await expect(player).toHaveReceivedMessage('- Everything is faster.', { timeout: 10_000 });

            await player.bot.chat('/hcb language download pt_br');
            await expect(player).toHaveReceivedMessage('Saved messages_pt_br.yml', { timeout: 10_000 });

            await player.bot.chat('/hcb report from the e2e spec');
            await expect(player).toHaveReceivedMessage('report-preview.txt', { timeout: 10_000 });
            await expect(seen.filter(request => request.method === 'POST').length).toBe(0);
            await player.bot.chat('/hcb report confirm');
            await expect(player).toHaveReceivedMessage('Report sent: https://paste.example/e2e', { timeout: 10_000 });

            await poll(() => (seen.length >= 3 ? true : undefined), {
                timeout: 5_000,
                message: () => `requests: ${JSON.stringify(seen)}`,
            });
            const report = seen.find(request => request.method === 'POST');
            await expect(report?.path).toBe('/v1/reports');
            await expect(report?.body).toContain('"plugin":"hardcoreban"');
            await expect(report?.body).toContain('"notes":"from the e2e spec"');
            for (const request of seen) {
                await expect(request.userAgent).toBe(`HardcoreBan/${version}`);
                if (request.method === 'GET') {
                    await expect(request.body).toBe('');
                }
            }
            await expect(seen.map(request => `${request.method} ${request.path}`).sort()).toEqual([
                'GET /v1/plugins/hardcoreban',
                'GET /v1/plugins/hardcoreban/translations/pt_br',
                'POST /v1/reports',
            ]);
        } finally {
            await new Promise<void>(resolve => standIn.close(() => resolve()));
            for (const permission of ['hardcoreban.changelog', 'hardcoreban.language', 'hardcoreban.report']) {
                await setPermission(server, player, permission, false);
            }
        }
    });
