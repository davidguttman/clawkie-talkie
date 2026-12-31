import { readFileSync } from 'node:fs';
import http, { type Server, type ServerResponse } from 'node:http';
import { fileURLToPath } from 'node:url';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SignalClient as SignalClientType, SignalEvent } from '../client/src/rtc/signal';
import { createSignalingService } from '../signaling/src/app';

const source = (path: string) => readFileSync(fileURLToPath(new URL(path, import.meta.url)), 'utf8');

/** Same contract as https://bouncebyte.dev: broadcast, no presence, no replay. */
class FakeRelay {
  readonly channels = new Map<string, Set<ServerResponse>>();
  readonly posts: Array<{ body: string; type: string | undefined; status: number }> = [];
  rejectNext: number[] = [];
  rejectSubscribe = 0;

  readonly server = http.createServer(async (req, res) => {
    const key = decodeURIComponent(req.url!.slice(1));
    if (req.method === 'GET') {
      if (this.rejectSubscribe) return void res.writeHead(this.rejectSubscribe).end();
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      res.write(':ok\n\n');
      const listeners = this.channels.get(key) ?? new Set();
      this.channels.set(key, listeners.add(res));
      res.on('close', () => listeners.delete(res));
      return;
    }
    let body = '';
    for await (const chunk of req) body += chunk;
    const status = this.rejectNext.shift() ?? (Buffer.byteLength(body) > 16_384 ? 413 : 201);
    this.posts.push({ body, type: req.headers['content-type'], status });
    if (status === 201) {
      for (const listener of this.channels.get(key) ?? []) listener.write(`data: ${body}\n\n`);
    }
    res.writeHead(status).end();
  });

  signals() {
    return this.posts.filter((p) => p.status === 201).map((p) => JSON.parse(p.body)).filter((m) => m.t === 'signal');
  }

  announces() {
    return this.posts.map((p) => JSON.parse(p.body)).filter((m) => m.t === 'announce');
  }
}

async function listen(server: Server): Promise<string> {
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  return `http://127.0.0.1:${(server.address() as { port: number }).port}`;
}

async function stop(server: Server): Promise<void> {
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
}

describe('relay signaling', () => {
  let relay: FakeRelay;
  let broker: ReturnType<typeof createSignalingService>;
  let brokerServer: Server;
  let relayUrl: string;
  let brokerUrl: string;
  let both: string;
  let SignalClient: typeof SignalClientType;
  let clients: SignalClientType[];

  beforeEach(async () => {
    vi.resetModules();
    ({ SignalClient } = await import('../client/src/rtc/signal'));
    relay = new FakeRelay();
    broker = createSignalingService();
    brokerServer = http.createServer(broker.handler);
    relayUrl = await listen(relay.server);
    brokerUrl = await listen(brokerServer);
    both = `relay+${relayUrl},${brokerUrl}`;
    clients = [];
  });

  afterEach(async () => {
    for (const client of clients) client.close();
    await stop(relay.server);
    await stop(brokerServer);
  });

  function make(role: 'host' | 'phone', peerId: string, signalServer = both, fallbackDelay = 200) {
    const client = new SignalClient({
      role, peerId, signalServer, fallbackDelay, roomName: 'host-a:session', baseReconnectDelay: 20,
    });
    clients.push(client);
    const announces: string[] = [];
    const signals: SignalEvent[] = [];
    const errors: Error[] = [];
    client.on('announce', ({ peerId: id }) => announces.push(id));
    client.on('signal', (event) => signals.push(event));
    client.on('error', (err) => errors.push(err));
    return { client, announces, signals, errors };
  }

  /** A host that answers announces the way the daemon does: once per phone. */
  function makeAnsweringHost(signalServer = both) {
    const host = make('host', 'host-a', signalServer);
    const seen = new Set<string>();
    host.client.on('announce', ({ peerId }) => {
      if (seen.has(peerId)) return;
      seen.add(peerId);
      void host.client.sendSignal(peerId, { type: 'offer', sdp: 'o' });
    });
    return host;
  }

  it('keeps the browser and daemon copies identical', () => {
    expect(source('../daemon/src/signal.ts')).toBe(source('../client/src/rtc/signal.ts'));
  });

  it('connects a new phone and new daemon without touching the broker from the phone', async () => {
    const host = makeAnsweringHost();
    host.client.subscribe();
    await vi.waitFor(() => expect(broker.subscriberCount).toBe(1));
    await vi.waitFor(() => expect(relay.channels.get('clawkie-host-a:session')?.size).toBe(1));

    const phone = make('phone', 'phone-1');
    phone.client.subscribe();
    await vi.waitFor(() => expect(phone.signals).toEqual([
      { from: 'host-a', to: 'phone-1', data: { type: 'offer', sdp: 'o' } },
    ]));
    await phone.client.sendSignal('host-a', { type: 'answer', sdp: 'a' });
    await vi.waitFor(() => expect(host.signals).toHaveLength(1));

    await new Promise((resolve) => setTimeout(resolve, 300));
    expect(broker.subscriberCount).toBe(1);
    expect(relay.announces()).toHaveLength(1);
  });

  it('new phone falls back to the broker for an old daemon, then skips the wait', async () => {
    makeAnsweringHost(brokerUrl).client.subscribe();
    await vi.waitFor(() => expect(broker.subscriberCount).toBe(1));

    const phone = make('phone', 'phone-1');
    phone.client.subscribe();
    await vi.waitFor(() => expect(phone.signals).toHaveLength(1));

    const second = make('phone', 'phone-2', both, 60_000);
    second.client.subscribe();
    await vi.waitFor(() => expect(second.signals).toHaveLength(1));
  });

  it('new daemon still answers an old broker-only phone', async () => {
    const host = makeAnsweringHost();
    host.client.subscribe();
    await vi.waitFor(() => expect(broker.subscriberCount).toBe(1));
    const phone = make('phone', 'phone-old', brokerUrl);
    phone.client.subscribe();
    await vi.waitFor(() => expect(phone.signals).toHaveLength(1));
    expect(relay.signals()).toHaveLength(0);
  });

  it('phone falls back at once, without surfacing an error, when the relay is down', async () => {
    relay.rejectSubscribe = 503;
    makeAnsweringHost().client.subscribe();
    await vi.waitFor(() => expect(broker.subscriberCount).toBe(1));
    const phone = make('phone', 'phone-1', both, 60_000);
    phone.client.subscribe();
    await vi.waitFor(() => expect(phone.signals).toHaveLength(1));
    expect(phone.errors).toHaveLength(0);
  });

  it('daemon survives the broker being retired', async () => {
    const dead = http.createServer((_req, res) => void res.writeHead(404).end());
    const deadUrl = await listen(dead);
    try {
      const host = makeAnsweringHost(`relay+${relayUrl},${deadUrl}`);
      host.client.subscribe();
      const phone = make('phone', 'phone-1', `relay+${relayUrl}`);
      phone.client.subscribe();
      await vi.waitFor(() => expect(phone.signals).toHaveLength(1), 3_000);
      await new Promise((resolve) => setTimeout(resolve, 100));
      expect(host.errors).toHaveLength(0);
    } finally {
      await stop(dead);
    }
  });

  it('reports an error once every server is failing', async () => {
    relay.rejectSubscribe = 503;
    const phone = make('phone', 'phone-1', `relay+${relayUrl}`);
    phone.client.subscribe();
    await vi.waitFor(() => expect(phone.errors.length).toBeGreaterThan(0));
    expect(phone.errors[0]!.message).toContain('503');
  });

  it('phone repeats its announce until a late daemon shows up', async () => {
    const phone = make('phone', 'phone-1', `relay+${relayUrl}`);
    phone.client.subscribe();
    await vi.waitFor(() => expect(relay.announces()).toHaveLength(1));
    makeAnsweringHost(`relay+${relayUrl}`).client.subscribe();
    await vi.waitFor(() => expect(phone.signals).toHaveLength(1), 3_000);
  });

  it('batches in order, stays under the size limit, and avoids a CORS preflight', async () => {
    const host = make('host', 'host-a', `relay+${relayUrl}`);
    const phone = make('phone', 'phone-1', `relay+${relayUrl}`);
    host.client.subscribe();
    phone.client.subscribe();
    await vi.waitFor(() => expect(host.announces).toContain('phone-1'), 3_000);

    const items = Array.from({ length: 30 }, (_, i) => ({ candidate: `${i}-${'x'.repeat(900)}` }));
    await Promise.all(items.map((data) => host.client.sendSignal('phone-1', data)));
    await vi.waitFor(() => expect(phone.signals.map((s) => s.data)).toEqual(items));
    expect(relay.signals()).toHaveLength(3);
    expect(relay.posts.every((p) => p.type?.startsWith('text/plain'))).toBe(true);
    expect(host.signals).toHaveLength(0);
  });

  it('retries a rate-limited signal', async () => {
    const host = make('host', 'host-a', `relay+${relayUrl}`);
    const phone = make('phone', 'phone-1', `relay+${relayUrl}`);
    host.client.subscribe();
    phone.client.subscribe();
    await vi.waitFor(() => expect(host.announces).toContain('phone-1'), 3_000);
    relay.rejectNext = [429];
    await host.client.sendSignal('phone-1', { type: 'offer', sdp: 'o' });
    await vi.waitFor(() => expect(phone.signals).toHaveLength(1));
  });

  it('ignores signals addressed to another phone on the same channel', async () => {
    const host = makeAnsweringHost(`relay+${relayUrl}`);
    host.client.subscribe();
    const one = make('phone', 'phone-1', `relay+${relayUrl}`);
    const two = make('phone', 'phone-2', `relay+${relayUrl}`);
    one.client.subscribe();
    two.client.subscribe();
    await vi.waitFor(() => expect(one.signals.length + two.signals.length).toBe(2), 3_000);
    expect(one.signals.map((s) => s.to)).toEqual(['phone-1']);
    expect(two.signals.map((s) => s.to)).toEqual(['phone-2']);
  });
});
