import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { PeekScreen, PixelKey } from '../components/PeekScreen';
import { useRtc } from '../rtc/RtcContext';
import {
  phoneToDaemon,
  type NewSessionDestinationOption,
  type NewSessionDestinationProvider,
  type NewSessionDestinationsCatalog,
  type RecentSession,
} from '../voice/protocol';
import type { RecentSessionFavoriteState } from '../storage';

const DASHBOARD_REFRESH_TIMEOUT_MS = 12_000;
const NEW_SESSION_CREATE_TIMEOUT_MS = 15_000;

type RefreshPhase = 'idle' | 'loading' | 'refreshing';

export function DashboardScreen({
  hostPeerId,
  onSelectSession,
  onHistory,
  onSettings,
}: {
  hostPeerId?: string | null;
  onSelectSession: (session: RecentSession) => void;
  onHistory?: () => void;
  onSettings?: () => void;
}) {
  const rtc = useRtc();
  const [refresh, setRefresh] = useState<{ phase: RefreshPhase; requestId: number; timedOut: boolean }>({
    phase: 'idle',
    requestId: 0,
    timedOut: false,
  });
  const [newSessionOpen, setNewSessionOpen] = useState(false);
  const showNewSession = rtc.newSessionsSupported;

  useEffect(() => {
    if (!showNewSession) setNewSessionOpen(false);
  }, [showNewSession]);

  useEffect(() => {
    if (!showNewSession || rtc.status !== 'open') return;
    rtc.requestNewSessionDestinations();
  }, [showNewSession, rtc.status, rtc.requestNewSessionDestinations]);

  const requestSessions = useCallback((phase: RefreshPhase = rtc.recentSessionsGeneratedAt ? 'refreshing' : 'loading') => {
    setRefresh((current) => ({
      phase,
      requestId: current.requestId + 1,
      timedOut: false,
    }));
    rtc.requestRecentSessions();
  }, [rtc]);

  useEffect(() => {
    if (rtc.status === 'open' && rtc.recentSessionsSupportStatus !== 'unsupported') {
      requestSessions('loading');
    }
  // Request once when the host rendezvous lane opens; the provider also
  // subscribes, but this makes the dashboard eager when opened from PWA.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [rtc.status]);

  useEffect(() => {
    if (rtc.recentSessionsResponseSeq <= 0) return;
    setRefresh((current) => ({ phase: 'idle', requestId: current.requestId, timedOut: false }));
  }, [rtc.recentSessionsResponseSeq]);

  useEffect(() => {
    if (refresh.phase === 'idle') return;
    const requestId = refresh.requestId;
    const timeout = window.setTimeout(() => {
      setRefresh((current) =>
        current.requestId === requestId && current.phase !== 'idle'
          ? { phase: 'idle', requestId: current.requestId, timedOut: true }
          : current,
      );
    }, DASHBOARD_REFRESH_TIMEOUT_MS);
    return () => window.clearTimeout(timeout);
  }, [refresh.phase, refresh.requestId]);

  const waiting = refresh.phase !== 'idle';
  const connectionLabel = formatConnectionLabel(rtc.status);
  const supportStatus = rtc.recentSessionsSupportStatus;
  const hasRecentSessionResponse = rtc.recentSessions.length > 0 || !!rtc.recentSessionsGeneratedAt;
  const showUnsupported = supportStatus === 'unsupported' && !hasRecentSessionResponse;
  const showTimedOut = refresh.timedOut && !hasRecentSessionResponse;
  const daemonRendezvousDetail = formatDaemonRendezvousDetail(rtc.detail);
  const showError = daemonRendezvousDetail && rtc.status !== 'open';

  if (newSessionOpen) {
    return (
      <NewSessionFlow
        onClose={() => setNewSessionOpen(false)}
        onCreated={(session) => {
          setNewSessionOpen(false);
          onSelectSession(session);
        }}
      />
    );
  }

  return (
    <PeekScreen
      title="Sessions"
      status={connectionLabel}
      tone={rtc.status === 'open' ? 'ok' : rtc.status === 'error' || rtc.status === 'closed' ? 'bad' : 'busy'}
      keys={
        <>
          {showNewSession && (
            <PixelKey go aria-label="New session" onClick={() => setNewSessionOpen(true)}>
              New
            </PixelKey>
          )}
          {onHistory && <PixelKey onClick={onHistory}>History</PixelKey>}
          {onSettings && <PixelKey onClick={onSettings}>Settings</PixelKey>}
        </>
      }
    >
      {showError && <Notice tone="error">{daemonRendezvousDetail}</Notice>}
      {showTimedOut && <Notice tone="warn">No recent-session response yet. The daemon may still be starting.</Notice>}
      {showUnsupported && <Notice tone="warn">This daemon does not support host dashboard session discovery.</Notice>}
      {rtc.canRetryConnection && (
        <PixelKey go onClick={() => rtc.retryConnection()}>
          Reconnect
        </PixelKey>
      )}
      <section aria-label="Recent OpenClaw sessions" className="peek-rows">
        {rtc.recentSessions.length > 0 ? (
          rtc.recentSessions.map((session) => (
            <SessionButton key={`${session.sessionKey}:${session.sessionId}`} session={session} onSelect={onSelectSession} />
          ))
        ) : (
          <EmptyState
            loading={waiting || supportStatus === 'probing'}
            connected={rtc.status === 'open'}
            unsupported={showUnsupported}
          />
        )}
      </section>
      {rtc.status === 'open' && (
        <button type="button" className="quiet-link" disabled={waiting} onClick={() => requestSessions()}>
          {waiting ? 'Refreshing…' : 'Refresh'}
        </button>
      )}
    </PeekScreen>
  );
}

function SessionButton({
  session,
  onSelect,
}: {
  session: RecentSessionFavoriteState;
  onSelect: (session: RecentSession) => void;
}) {
  const favorite = session.favorite === true;
  const preview = formatSessionPreview(session);
  return (
    <button type="button" className={favorite ? 'peek-row peek-row-star' : 'peek-row'} onClick={() => onSelect(session)}>
      <span className="peek-row-title" title={session.displayLabel}>
        {session.displayLabel}
      </span>
      <span className="peek-row-meta">
        <span>{session.agent || 'unknown'}</span>
        {session.channel && <span>{session.channel}</span>}
        {session.lastActivity && <span>{formatRelativeActivity(session.lastActivity)}</span>}
      </span>
      {preview && (
        <span className="peek-row-text">
          {preview.tone === 'latest' && `${preview.label}: `}
          {preview.text}
        </span>
      )}
    </button>
  );
}

type NewSessionCreatePhase =
  | { phase: 'idle' }
  | { phase: 'creating'; requestId: string }
  | { phase: 'error'; message: string };

export function filterNewSessionDestinations(
  destinations: NewSessionDestinationOption[],
  query: string,
): NewSessionDestinationOption[] {
  const normalized = query.trim().toLowerCase();
  if (!normalized) return destinations;
  return destinations.filter(
    (destination) =>
      destination.label.toLowerCase().includes(normalized) ||
      destination.target.toLowerCase().includes(normalized) ||
      (destination.group ?? '').toLowerCase().includes(normalized),
  );
}

export function groupNewSessionDestinations(
  destinations: NewSessionDestinationOption[],
): { group?: string; destinations: NewSessionDestinationOption[] }[] {
  const groups: { group?: string; destinations: NewSessionDestinationOption[] }[] = [];
  const byGroup = new Map<string, NewSessionDestinationOption[]>();
  for (const destination of destinations) {
    const key = destination.group ?? '';
    let bucket = byGroup.get(key);
    if (!bucket) {
      bucket = [];
      byGroup.set(key, bucket);
      groups.push({ ...(destination.group ? { group: destination.group } : {}), destinations: bucket });
    }
    bucket.push(destination);
  }
  return groups;
}

// The picker only ever shows creatable choices: the local web session
// plus channel providers the daemon backed with real parent channels.
// Anything else — providers without destinations, non-available
// statuses from older daemons — is omitted entirely rather than shown
// as a disabled card or "not supported yet" placeholder.
export function listSelectableNewSessionProviders(
  catalog: NewSessionDestinationsCatalog,
): NewSessionDestinationProvider[] {
  return catalog.providers.filter(
    (provider) =>
      provider.status === 'available' &&
      (provider.kind === 'local' || provider.destinations.length > 0),
  );
}

export function formatNewSessionCreateError(message: unknown): string {
  const code = typeof message === 'string' ? message : '';
  if (code === 'new_session_destination_unsupported') {
    return 'The daemon cannot create sessions for that destination.';
  }
  if (
    code === 'invalid_new_session_request' ||
    code === 'invalid_new_session_agent' ||
    code === 'invalid_new_session_target' ||
    code === 'invalid_new_session_account'
  ) {
    return 'The daemon rejected the new-session request.';
  }
  if (code === 'discord_thread_create_failed') {
    return 'The daemon could not create the Discord thread.';
  }
  if (code === 'discord_thread_id_unresolved') {
    return 'Discord did not return a usable thread id.';
  }
  if (code === 'slack_thread_create_failed') {
    return 'The daemon could not start the Slack thread.';
  }
  if (code === 'slack_thread_ts_unresolved') {
    return 'Slack did not return a usable thread timestamp.';
  }
  if (code === 'new_session_timeout') {
    return 'No response from the daemon. Try again.';
  }
  return code ? `Session creation failed: ${code}` : 'Session creation failed.';
}

function makeNewSessionRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `new-session-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function isNewSessionDestinationsCatalog(value: unknown): value is NewSessionDestinationsCatalog {
  return (
    !!value &&
    typeof value === 'object' &&
    Array.isArray((value as { providers?: unknown }).providers)
  );
}

function webOnlyNewSessionDestinationsCatalog(): NewSessionDestinationsCatalog {
  return {
    generatedAt: '',
    providers: [
      {
        id: 'webchat',
        label: 'Web only (no chat channel)',
        kind: 'local',
        status: 'available',
        destinations: [],
      },
    ],
  };
}

function NewSessionFlow({
  onClose,
  onCreated,
}: {
  onClose: () => void;
  onCreated: (session: RecentSession) => void;
}) {
  const rtc = useRtc();
  const { sendControl, addControlListener } = rtc;
  const [catalog, setCatalog] = useState<NewSessionDestinationsCatalog | null>(
    rtc.newSessionDestinationsCatalog ?? webOnlyNewSessionDestinationsCatalog(),
  );
  const [providerId, setProviderId] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [create, setCreate] = useState<NewSessionCreatePhase>({ phase: 'idle' });
  const creatingRequestIdRef = useRef<string | null>(null);
  const onCreatedRef = useRef(onCreated);
  onCreatedRef.current = onCreated;

  useEffect(() => {
    if (rtc.newSessionDestinationsCatalog) setCatalog(rtc.newSessionDestinationsCatalog);
  }, [rtc.newSessionDestinationsCatalog, rtc.newSessionDestinationsResponseSeq]);

  useEffect(() => {
    if (!rtc.newSessionDestinationsCatalog) rtc.requestNewSessionDestinations();
  }, [rtc.newSessionDestinationsCatalog, rtc.requestNewSessionDestinations]);

  useEffect(() => {
    return addControlListener((msg) => {
      if (msg.t === 'sessions.destinations' && isNewSessionDestinationsCatalog(msg.catalog)) {
        setCatalog(msg.catalog);
        return;
      }
      if (
        msg.t === 'sessions.created' &&
        typeof msg.requestId === 'string' &&
        msg.requestId === creatingRequestIdRef.current &&
        msg.session &&
        typeof msg.session === 'object'
      ) {
        creatingRequestIdRef.current = null;
        setCreate({ phase: 'idle' });
        onCreatedRef.current(msg.session as RecentSession);
        return;
      }
      if (
        msg.t === 'sessions.create.error' &&
        typeof msg.requestId === 'string' &&
        msg.requestId === creatingRequestIdRef.current
      ) {
        creatingRequestIdRef.current = null;
        setCreate({ phase: 'error', message: formatNewSessionCreateError(msg.message) });
      }
    });
  }, [addControlListener]);

  useEffect(() => {
    if (create.phase !== 'creating') return;
    const requestId = create.requestId;
    const timeout = window.setTimeout(() => {
      setCreate((current) => {
        if (current.phase !== 'creating' || current.requestId !== requestId) return current;
        creatingRequestIdRef.current = null;
        return { phase: 'error', message: formatNewSessionCreateError('new_session_timeout') };
      });
    }, NEW_SESSION_CREATE_TIMEOUT_MS);
    return () => window.clearTimeout(timeout);
  }, [create]);

  const startCreate = useCallback(
    (input: { providerId: string; target?: string; accountId?: string }) => {
      const requestId = makeNewSessionRequestId();
      creatingRequestIdRef.current = requestId;
      setCreate({ phase: 'creating', requestId });
      sendControl(
        phoneToDaemon.sessionsCreateRequest({
          requestId,
          providerId: input.providerId,
          ...(input.target ? { target: input.target } : {}),
          ...(input.accountId ? { accountId: input.accountId } : {}),
        }),
      );
    },
    [sendControl],
  );

  const creating = create.phase === 'creating';
  const destinationsStillLoading = !rtc.newSessionDestinationsCatalog;
  const selectableProviders = useMemo(
    () => (catalog ? listSelectableNewSessionProviders(catalog) : []),
    [catalog],
  );
  const activeProvider = providerId
    ? selectableProviders.find((provider) => provider.id === providerId) ?? null
    : null;
  const filteredGroups = useMemo(
    () =>
      activeProvider
        ? groupNewSessionDestinations(filterNewSessionDestinations(activeProvider.destinations, query))
        : [],
    [activeProvider, query],
  );

  const back = () => {
    if (!activeProvider) return onClose();
    setProviderId(null);
    setQuery('');
  };

  return (
    <PeekScreen
      title={activeProvider ? activeProvider.label : 'New session'}
      status={creating ? 'Creating session…' : undefined}
      tone={create.phase === 'error' ? 'bad' : creating ? 'busy' : 'ok'}
      onBack={creating ? undefined : back}
    >
      {create.phase === 'error' && <Notice tone="error">{create.message}</Notice>}
      {catalog && !activeProvider && !creating && (
        <section aria-label="New session" className="peek-rows">
          {selectableProviders.map((provider) => (
            <button
              key={provider.id}
              type="button"
              className="peek-row"
              onClick={() => {
                if (provider.kind === 'local') {
                  startCreate({ providerId: provider.id });
                  return;
                }
                setProviderId(provider.id);
                setQuery('');
              }}
            >
              <span className="peek-row-title">{provider.label}</span>
              <span className="peek-row-text">
                {provider.kind === 'local'
                  ? 'Voice only. Replies stay in the app.'
                  : `${provider.destinations.length} channel${provider.destinations.length === 1 ? '' : 's'}`}
              </span>
            </button>
          ))}
          {destinationsStillLoading && (
            <div role="status" className="peek-empty">
              Loading chat destinations in the background…
            </div>
          )}
        </section>
      )}
      {catalog && activeProvider && !creating && (
        <section aria-label="New session" className="peek-rows">
          <input
            type="text"
            className="peek-search"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            placeholder="Search"
            aria-label="Search destinations"
            autoFocus
          />
          {filteredGroups.length === 0 && (
            <div className="peek-empty">
              {activeProvider.destinations.length === 0
                ? 'No writable destinations reported by the daemon.'
                : 'No destinations match your search.'}
            </div>
          )}
          {filteredGroups.map((group) => (
            <div key={group.group ?? ''} className="peek-rows">
              {group.group && <h2>{group.group}</h2>}
              {group.destinations.map((destination) => (
                <button
                  key={destination.id}
                  type="button"
                  className="peek-row"
                  onClick={() =>
                    startCreate({
                      providerId: activeProvider.id,
                      target: destination.target,
                      ...(destination.accountId ? { accountId: destination.accountId } : {}),
                    })
                  }
                >
                  <span className="peek-row-title" title={destination.target}>
                    {destination.label}
                  </span>
                </button>
              ))}
            </div>
          ))}
        </section>
      )}
    </PeekScreen>
  );
}

function formatSessionPreview(session: RecentSession): { label: string; text: string; tone: 'assistant' | 'latest' } | null {
  const assistantPreview = session.lastAssistantPreview?.trim();
  if (assistantPreview) return { label: 'Agent', text: assistantPreview, tone: 'assistant' };
  const latestPreview = session.lastMessagePreview?.trim();
  if (!latestPreview) return null;
  const role = session.lastMessageRole?.trim().toLowerCase();
  return {
    label: role && role !== 'assistant' ? `Latest ${role}` : 'Latest',
    text: latestPreview,
    tone: 'latest',
  };
}

function Notice({ children, tone }: { children: ReactNode; tone: 'warn' | 'error' }) {
  return (
    <div role="status" className={`peek-notice peek-notice-${tone}`}>
      {children}
    </div>
  );
}

function EmptyState({
  loading,
  connected,
  unsupported,
}: {
  loading: boolean;
  connected: boolean;
  unsupported: boolean;
}) {
  const message = unsupported
    ? 'Session discovery is unavailable for this daemon.'
    : loading
      ? 'Loading recent sessions…'
      : connected
        ? 'No recent sessions yet. Start or resume an OpenClaw conversation, then refresh.'
        : 'Connecting to the daemon before loading sessions…';

  return <div className="peek-empty">{message}</div>;
}

function formatConnectionLabel(status: string): string {
  if (status === 'open') return 'Connected';
  if (status === 'connecting') return 'Connecting…';
  if (status === 'error') return 'Can’t connect';
  if (status === 'closed') return 'Disconnected';
  return 'Waiting…';
}

function formatDaemonRendezvousDetail(detail?: string): string | null {
  if (!detail || detail === 'session_replaced') return null;
  if (detail === 'unsupported_daemon_protocol') {
    return 'Daemon protocol/capability mismatch. Update the installed daemon.';
  }
  return `Daemon rendezvous error: ${detail}`;
}

export function formatRelativeActivity(value: string, now = Date.now()): string {
  const ts = Date.parse(value);
  if (!Number.isFinite(ts)) return value;
  const elapsedMs = Math.max(0, now - ts);
  const elapsedMinutes = Math.floor(elapsedMs / 60_000);
  if (elapsedMinutes < 1) return 'just now';
  if (elapsedMinutes < 60) return `${elapsedMinutes}m ago`;
  const elapsedHours = Math.floor(elapsedMinutes / 60);
  if (elapsedHours < 24) return `${elapsedHours}h ago`;
  return `${Math.floor(elapsedHours / 24)}d ago`;
}
