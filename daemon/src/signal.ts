// Signaling client. daemon/src/signal.ts and client/src/rtc/signal.ts are
// byte-identical copies (pinned by test/relaySignaling.test.ts); edit both.
//
// `signalServer` is a comma-separated list, in order of preference:
//   relay+https://host   BounceByte-style broadcast relay (GET/POST /:channel)
//   https://host         rambly-style room broker (/subscribe, /signal)
//
// The host (daemon) listens on every server at once. A phone starts with the
// first and only brings up the rest if that one fails or nobody answers, which
// is what happens when the installed daemon predates the relay.

export type SignalData = Record<string, unknown>;

export interface AnnounceEvent {
  peerId: string;
}

export interface SignalEvent {
  from: string;
  to: string;
  data: SignalData;
}

export type SignalRole = 'host' | 'phone';

export interface SignalClientOptions {
  signalServer: string;
  peerId: string;
  roomName: string;
  role: SignalRole;
  maxReconnectDelay?: number;
  baseReconnectDelay?: number;
  fallbackDelay?: number;
}

export interface SignalServerSpec {
  kind: 'relay' | 'broker';
  url: string;
}

const RELAY_PREFIX = 'relay+';
const RELAY_CHANNEL_PREFIX = 'clawkie-';
// The relay rejects bodies over 16 KiB; leave room for the envelope.
const RELAY_MAX_BATCH_BYTES = 12_000;
// Trickled ICE candidates arrive in clumps. Batching keeps a phone and daemon
// sharing one IP inside the relay's per-source request limit.
const RELAY_BATCH_MS = 100;
const RELAY_SEND_ATTEMPTS = 5;
const RELAY_MAX_RETRY_DELAY_MS = 5_000;
// The relay heartbeats every 15s. Silence means a dead socket (e.g. the
// machine slept), which would otherwise leave the daemon unreachable.
const RELAY_IDLE_TIMEOUT_MS = 50_000;
// The relay cuts every stream after 5 minutes, which fetch reports as an error.
// Losing a stream that has lived this long is routine: reconnect at once, and
// only report a problem if that reconnect fails.
const ROUTINE_STREAM_LIFETIME_MS = 30_000;
// The relay has no presence and no replay, so a phone repeats its announce
// until the daemon signals it.
const ANNOUNCE_DELAYS_MS = [1_000, 2_000, 3_000, 5_000];
const DEFAULT_FALLBACK_DELAY_MS = 2_500;

export function parseSignalServers(value: string): SignalServerSpec[] {
  const specs = value
    .split(',')
    .map((entry) => entry.trim())
    .filter(Boolean)
    .map((entry): SignalServerSpec => {
      const relay = entry.startsWith(RELAY_PREFIX);
      const url = (relay ? entry.slice(RELAY_PREFIX.length) : entry).replace(/\/+$/, '');
      return { kind: relay ? 'relay' : 'broker', url };
    });
  if (specs.length === 0) throw new Error('No signaling server configured');
  return specs;
}

async function* parseSseStream(
  stream: ReadableStream<Uint8Array>,
  onActivity: () => void,
): AsyncGenerator<{ event: string; data: string }> {
  const decoder = new TextDecoder();
  const reader = stream.getReader();
  let buffer = '';
  let currentEvent = 'message';
  let currentData: string[] = [];

  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      onActivity();
      buffer += decoder.decode(value, { stream: true });

      const lines = buffer.split('\n');
      buffer = lines.pop()!;

      for (const line of lines) {
        if (line === '') {
          if (currentData.length > 0) {
            yield { event: currentEvent, data: currentData.join('\n') };
          }
          currentEvent = 'message';
          currentData = [];
        } else if (line.startsWith('event:')) {
          currentEvent = line.slice(6).trim();
        } else if (line.startsWith('data:')) {
          currentData.push(line.slice(5).trimStart());
        }
      }
    }
  } finally {
    try { reader.releaseLock(); } catch { /* ignore */ }
  }

  if (currentData.length > 0) {
    yield { event: currentEvent, data: currentData.join('\n') };
  }
}

interface TransportOptions {
  url: string;
  peerId: string;
  roomName: string;
  role: SignalRole;
  maxReconnectDelay: number;
  baseReconnectDelay: number;
  onOpen: () => void;
  onError: (err: Error) => void;
  onAnnounce: (peerId: string) => void;
  onSignal: (event: SignalEvent) => void;
}

abstract class SseTransport {
  protected closed = false;
  protected readonly idleTimeoutMs: number = 0;
  private started = false;
  private abortController: AbortController | null = null;
  private reconnectAttempt = 0;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(protected readonly opts: TransportOptions) {}

  protected abstract subscribeUrl(): string;
  protected abstract handleMessage(msg: { event: string; data: string }): void;
  abstract send(to: string, data: SignalData): Promise<void>;
  protected onStreamOpen(): void {}
  /** The other side has answered; stop asking for it. */
  markAnswered(): void {}

  start(): void {
    if (this.started || this.closed) return;
    this.started = true;
    void this.connect();
  }

  close(): void {
    this.closed = true;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    this.abortController?.abort();
    this.abortController = null;
  }

  private async connect(): Promise<void> {
    if (this.closed) return;
    const controller = new AbortController();
    this.abortController = controller;

    let idleTimer: ReturnType<typeof setTimeout> | null = null;
    const touch = () => {
      if (!this.idleTimeoutMs) return;
      if (idleTimer) clearTimeout(idleTimer);
      idleTimer = setTimeout(() => controller.abort(), this.idleTimeoutMs);
    };

    let openedAt = 0;
    let failure: Error | null = null;
    try {
      touch();
      const res = await fetch(this.subscribeUrl(), {
        signal: controller.signal,
        headers: { Accept: 'text/event-stream' },
      });
      if (!res.ok) throw new Error(`SSE subscribe failed: ${res.status} ${res.statusText}`);
      if (!res.body) throw new Error('SSE response has no body');
      if (this.closed) return;

      openedAt = Date.now();
      this.reconnectAttempt = 0;
      this.opts.onOpen();
      this.onStreamOpen();

      for await (const msg of parseSseStream(res.body as ReadableStream<Uint8Array>, touch)) {
        if (this.closed) return;
        try {
          this.handleMessage(msg);
        } catch {
          // Malformed payload — skip
        }
      }
    } catch (err) {
      failure = err instanceof Error ? err : new Error(String(err));
    } finally {
      if (idleTimer) clearTimeout(idleTimer);
    }

    if (this.closed) return;
    const routine = openedAt > 0 && Date.now() - openedAt >= ROUTINE_STREAM_LIFETIME_MS;
    if (failure && !routine) this.opts.onError(failure);
    if (this.closed) return;
    this.scheduleReconnect(routine);
  }

  private scheduleReconnect(immediately: boolean): void {
    const delay = Math.min(
      this.opts.baseReconnectDelay * 2 ** this.reconnectAttempt,
      this.opts.maxReconnectDelay,
    );
    const jitter = immediately ? 0 : delay * (0.75 + Math.random() * 0.5);
    this.reconnectAttempt++;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      void this.connect();
    }, jitter);
  }
}

/** Rambly-style broker: the server tracks rooms and announces new peers. */
class BrokerTransport extends SseTransport {
  protected subscribeUrl(): string {
    const { url, peerId, roomName } = this.opts;
    return `${url}/subscribe?id=${encodeURIComponent(peerId)}&room=${encodeURIComponent(roomName)}`;
  }

  async send(to: string, data: SignalData): Promise<void> {
    const res = await fetch(`${this.opts.url}/signal?room=${encodeURIComponent(this.opts.roomName)}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ from: this.opts.peerId, to, data }),
    });
    if (!res.ok) throw new Error(`sendSignal failed: ${res.status} ${res.statusText}`);
  }

  protected handleMessage(msg: { event: string; data: string }): void {
    if (msg.event === 'announce') {
      const peerId = msg.data.trim();
      if (peerId && peerId !== this.opts.peerId) this.opts.onAnnounce(peerId);
    } else if (msg.event === 'signal') {
      const payload = JSON.parse(msg.data) as SignalEvent;
      if (payload.to === this.opts.peerId) this.opts.onSignal(payload);
    }
  }
}

type RelayMessage =
  | { v: 1; t: 'announce'; from: string }
  | { v: 1; t: 'signal'; from: string; to: string; data: SignalData[] };

interface PendingBatch {
  items: SignalData[];
  done: Promise<void>;
}

/**
 * Broadcast relay: everyone on the channel sees every message, including the
 * sender. Presence and addressing live in the message envelope.
 */
class RelayTransport extends SseTransport {
  protected override readonly idleTimeoutMs = RELAY_IDLE_TIMEOUT_MS;
  private readonly pending = new Map<string, PendingBatch>();
  private sendQueue: Promise<void> = Promise.resolve();
  private announceTimer: ReturnType<typeof setTimeout> | null = null;
  private answered = false;

  protected subscribeUrl(): string {
    return `${this.opts.url}/${encodeURIComponent(RELAY_CHANNEL_PREFIX + this.opts.roomName)}`;
  }

  protected override onStreamOpen(): void {
    if (this.opts.role === 'phone') this.announce(0);
  }

  override markAnswered(): void {
    this.answered = true;
    if (this.announceTimer) clearTimeout(this.announceTimer);
    this.announceTimer = null;
  }

  override close(): void {
    this.markAnswered();
    super.close();
  }

  send(to: string, data: SignalData): Promise<void> {
    const open = this.pending.get(to);
    if (open) {
      open.items.push(data);
      return open.done;
    }
    const items = [data];
    const done = new Promise<void>((resolve) => setTimeout(resolve, RELAY_BATCH_MS)).then(() => {
      this.pending.delete(to);
      const sent = this.sendQueue.then(() => this.postSignals(to, items));
      // Keep later batches in order without inheriting this one's failure.
      this.sendQueue = sent.catch(() => {});
      return sent;
    });
    this.pending.set(to, { items, done });
    return done;
  }

  protected handleMessage(msg: { event: string; data: string }): void {
    const payload = JSON.parse(msg.data) as RelayMessage;
    if (payload.v !== 1 || typeof payload.from !== 'string' || payload.from === this.opts.peerId) return;
    if (payload.t === 'announce') {
      if (this.opts.role === 'host') this.opts.onAnnounce(payload.from);
    } else if (payload.t === 'signal' && payload.to === this.opts.peerId && Array.isArray(payload.data)) {
      for (const data of payload.data) {
        this.opts.onSignal({ from: payload.from, to: payload.to, data });
      }
    }
  }

  private announce(attempt: number): void {
    if (this.closed || this.answered) return;
    if (this.announceTimer) clearTimeout(this.announceTimer);
    void this.post({ v: 1, t: 'announce', from: this.opts.peerId }).catch(() => {
      // The next announce is the retry.
    });
    const delay = ANNOUNCE_DELAYS_MS[Math.min(attempt, ANNOUNCE_DELAYS_MS.length - 1)];
    this.announceTimer = setTimeout(() => this.announce(attempt + 1), delay);
  }

  private async postSignals(to: string, items: SignalData[]): Promise<void> {
    const encoder = new TextEncoder();
    let batch: SignalData[] = [];
    let batchBytes = 0;
    const flush = async () => {
      if (batch.length === 0) return;
      const data = batch;
      batch = [];
      batchBytes = 0;
      await this.postWithRetry({ v: 1, t: 'signal', from: this.opts.peerId, to, data });
    };
    for (const item of items) {
      const bytes = encoder.encode(JSON.stringify(item)).byteLength + 1;
      if (batchBytes + bytes > RELAY_MAX_BATCH_BYTES) await flush();
      batch.push(item);
      batchBytes += bytes;
    }
    await flush();
  }

  private async postWithRetry(message: RelayMessage): Promise<void> {
    for (let attempt = 1; ; attempt++) {
      if (this.closed) return;
      let retryAfterMs = 0;
      let failure: Error;
      try {
        const res = await this.post(message);
        if (res.ok) return;
        failure = new Error(`sendSignal failed: ${res.status} ${res.statusText}`);
        if (res.status !== 429 && res.status < 500) throw new PermanentSendError(failure.message);
        // Not CORS-exposed, so browsers usually see null and use the backoff.
        retryAfterMs = Number(res.headers.get('retry-after')) * 1_000 || 0;
      } catch (err) {
        if (err instanceof PermanentSendError) throw err;
        failure = err instanceof Error ? err : new Error(String(err));
      }
      if (attempt >= RELAY_SEND_ATTEMPTS) throw failure;
      const delay = Math.min(Math.max(retryAfterMs, 250 * 2 ** attempt), RELAY_MAX_RETRY_DELAY_MS);
      await new Promise((resolve) => setTimeout(resolve, delay));
    }
  }

  private post(message: RelayMessage): Promise<Response> {
    // A bare string body is text/plain, which avoids a CORS preflight that
    // would count against the relay's request limit.
    return fetch(this.subscribeUrl(), { method: 'POST', body: JSON.stringify(message) });
  }
}

class PermanentSendError extends Error {}

interface SignalClientEvents {
  announce: AnnounceEvent;
  signal: SignalEvent;
  error: Error;
  open: void;
  close: void;
}

type Listener<T> = (event: T) => void;

interface TransportState {
  spec: SignalServerSpec;
  transport: SseTransport;
  failed: boolean;
}

// Which server last reached a daemon. When it was a fallback, later
// connections in this page skip the wait.
let lastAnsweredUrl: string | null = null;

export class SignalClient {
  readonly peerId: string;
  private readonly role: SignalRole;
  private readonly fallbackDelay: number;
  private readonly states: TransportState[];
  // Transports each remote peer has been heard on, first heard first.
  private readonly routes = new Map<string, TransportState[]>();
  private fallbackTimer: ReturnType<typeof setTimeout> | null = null;
  private closed = false;

  private readonly listeners: { [E in keyof SignalClientEvents]: Set<Listener<SignalClientEvents[E]>> } = {
    announce: new Set(),
    signal: new Set(),
    error: new Set(),
    open: new Set(),
    close: new Set(),
  };

  constructor(opts: SignalClientOptions) {
    this.peerId = opts.peerId;
    this.role = opts.role;
    this.fallbackDelay = opts.fallbackDelay ?? DEFAULT_FALLBACK_DELAY_MS;
    this.states = parseSignalServers(opts.signalServer).map((spec) => {
      const Transport = spec.kind === 'relay' ? RelayTransport : BrokerTransport;
      const state: TransportState = {
        spec,
        failed: false,
        transport: new Transport({
          url: spec.url,
          peerId: opts.peerId,
          roomName: opts.roomName,
          role: opts.role,
          maxReconnectDelay: opts.maxReconnectDelay ?? 30_000,
          baseReconnectDelay: opts.baseReconnectDelay ?? 1_000,
          onOpen: () => {
            state.failed = false;
            this.emit('open', undefined);
          },
          onError: (err) => this.handleTransportError(state, err),
          onAnnounce: (peerId) => {
            this.addRoute(peerId, state);
            this.emit('announce', { peerId });
          },
          onSignal: (event) => {
            this.addRoute(event.from, state);
            this.handleAnswered(state);
            this.emit('signal', event);
          },
        }),
      };
      return state;
    });
  }

  on<E extends keyof SignalClientEvents>(event: E, cb: Listener<SignalClientEvents[E]>): () => void {
    this.listeners[event].add(cb);
    return () => {
      this.listeners[event].delete(cb);
    };
  }

  subscribe(): void {
    if (this.closed) return;
    const usedFallback = this.states.slice(1).some((s) => s.spec.url === lastAnsweredUrl);
    if (this.role === 'host' || usedFallback) {
      this.startAll();
      return;
    }
    this.states[0]!.transport.start();
    if (this.states.length > 1) {
      this.fallbackTimer = setTimeout(() => this.startAll(), this.fallbackDelay);
    }
  }

  close(): void {
    if (this.closed) return;
    this.closed = true;
    this.clearFallback();
    for (const { transport } of this.states) transport.close();
    this.emit('close', undefined);
  }

  async sendSignal(to: string, data: SignalData): Promise<void> {
    const routes = this.routes.get(to) ?? this.states;
    let failure: unknown;
    for (const { transport } of [...routes]) {
      try {
        await transport.send(to, data);
        return;
      } catch (err) {
        failure = err;
      }
    }
    throw failure;
  }

  private startAll(): void {
    this.clearFallback();
    for (const { transport } of this.states) transport.start();
  }

  private clearFallback(): void {
    if (this.fallbackTimer) clearTimeout(this.fallbackTimer);
    this.fallbackTimer = null;
  }

  private addRoute(peerId: string, state: TransportState): void {
    const routes = this.routes.get(peerId);
    if (!routes) {
      // Bounded: a long-lived daemon sees a new random peer id per connection.
      if (this.routes.size >= 256) this.routes.delete(this.routes.keys().next().value!);
      this.routes.set(peerId, [state]);
    } else if (!routes.includes(state)) {
      routes.push(state);
    }
  }

  private handleAnswered(state: TransportState): void {
    if (this.role !== 'phone') return;
    lastAnsweredUrl = state.spec.url;
    this.clearFallback();
    for (const { transport } of this.states) transport.markAnswered();
  }

  // One server being down is not an error while another may still work.
  private handleTransportError(state: TransportState, err: Error): void {
    state.failed = true;
    if (this.fallbackTimer) this.startAll();
    if (this.states.every((s) => s.failed)) this.emit('error', err);
  }

  private emit<E extends keyof SignalClientEvents>(event: E, payload: SignalClientEvents[E]): void {
    for (const cb of this.listeners[event]) {
      try {
        cb(payload);
      } catch (err) {
        console.error(`[signal] ${event} listener threw`, err);
      }
    }
  }
}
