import { useCallback, useEffect, useRef, useState } from 'react';
import { HIFI, type AccentKey } from '../tokens';
import { NightDriveScene, PixelGlyph, useSceneLayout, type SceneLayout } from '../components/NightDriveScene';
import { useDrivingLoop, type DrivingState } from '../voice/drivingLoop';
import {
  getRemoteTtsAudioDebugSnapshot,
  playPttPressTone,
  unlockDaemonTtsAudio,
} from '../voice/tts';
import { useRtc } from '../rtc/RtcContext';
import type { RecentSession } from '../voice/protocol';
import { readSttChunkConfigFromLocation } from '../voice/sttDaemon';
import { holdMusicTrackLabel } from '../voice/holdMusicCatalog';
import {
  getHoldMusicMuted,
  getCurrentHoldMusicTrack,
  subscribeHoldMusicCurrentTrack,
  setHoldMusicMuted,
  subscribeHoldMusicMuted,
} from '../voice/holdMusic';

// Runtime driving surface driven by the daemon-owned state machine in
// ../voice/drivingLoop.ts. The phone only captures mic PCM and plays
// daemon-streamed TTS audio; STT, reply generation, and TTS all terminate
// on the daemon side.


export interface DrivingManualReplay {
  text: string;
  mode: 'audio' | 'text';
  analyser: AnalyserNode | null;
  onSilence: () => void;
}

const HEADER_HEIGHT = 58;
/** The talk key is the biggest thing on the dashboard: about a fifth of the screen. */
const talkKeyHeight = (screen: number) => Math.round(Math.min(190, Math.max(112, screen * 0.2)));
/** The talk key, the small keys under it, and the space around them. */
const dashboardHeight = (screen: number) => talkKeyHeight(screen) + 102;
/** Keeps the square keys clear of a phone's rounded screen corners. */
const CORNER = 20;

export function DrivingScreen({
  accent = 'magenta',
  fontMode = 'mono',
  onReplay,
  canReplay = false,
  manualReplay = null,
  restoredAssistantText = null,
  onSessions,
  onSettings,
  compact = false,
  sessionId,
  hostPeerId,
  threadId,
  favoriteSession,
}: {
  accent?: AccentKey;
  fontMode?: 'mono' | 'sans';
  onReplay?: () => void | Promise<void>;
  canReplay?: boolean;
  manualReplay?: DrivingManualReplay | null;
  restoredAssistantText?: string | null;
  onSessions?: () => void;
  onSettings?: () => void;
  compact?: boolean;
  sessionId?: string;
  hostPeerId?: string | null;
  threadId?: string;
  favoriteSession?: RecentSession;
}) {
  const accentCfg = HIFI.accents[accent] || HIFI.accents.magenta;
  const debugMode = useDebugMode();
  const [holdMusicMuted, setHoldMusicMutedState] = useState(() => getHoldMusicMuted());
  const [holdMusicTrack, setHoldMusicTrack] = useState<string | null>(null);
  const rtc = useRtc();
  const loop = useDrivingLoop({
    sessionId,
    threadId,
    hostPeerId,
    rtc: {
      status: rtc.status,
      hasClient: rtc.hasClient,
      sendControl: rtc.sendControl,
      sendBinary: rtc.sendBinary,
      addControlListener: rtc.addControlListener,
      addBinaryListener: rtc.addBinaryListener,
    },
  });

  const {
    state,
    liveText,
    isTranscribing,
    lastTurn,
    intensities,
    error,
    daemonConnected,
    tap,
  } = loop;

  useEffect(() => {
    return subscribeHoldMusicMuted(setHoldMusicMutedState);
  }, []);

  useEffect(() => {
    setHoldMusicTrack(getCurrentHoldMusicTrack());
    return subscribeHoldMusicCurrentTrack((track) => setHoldMusicTrack(track));
  }, []);

  const replayActive = !!manualReplay;
  const displayState: DrivingState = replayActive ? 'ai' : state;
  const displayTap = replayActive ? manualReplay.onSilence : tap;
  const recentSessions = rtc.recentSessions;
  const activeSession = recentSessions.find(
    (session) => session.sessionId === sessionId || session.sessionKey === sessionId,
  );
  const favoriteSessionTarget = activeSession ?? favoriteSession;
  const activeSessionFavorite = Boolean(activeSession?.favorite);
  const headerLabel = buildHeaderLabel(activeSession);
  const restoredAssistantPreview =
    trimString(restoredAssistantText) ||
    trimString(activeSession?.lastAssistantPreview) ||
    trimString(favoriteSession?.lastAssistantPreview);
  const restoredLastTurn =
    state === 'idle' && restoredAssistantPreview
      ? { who: 'ai' as const, text: restoredAssistantPreview }
      : null;
  const displayIntensities = useReplayDisplayIntensities(
    replayActive,
    manualReplay?.analyser ?? null,
    intensities,
  );

  const isRec = displayState === 'recording';
  const isAI = displayState === 'ai';
  const isThink = displayState === 'thinking';

  const stateColor = isRec
    ? accentCfg.rec
    : isAI
      ? HIFI.ai
      : isThink
        ? HIFI.think
        : HIFI.ink3;

  const baseFont = fontMode === 'sans' ? HIFI.fonts.sans : HIFI.fonts.mono;
  // Compact gutter raised from 2 → 8 so the top-right status pill + gear
  // always sit well inside the viewport on narrow phones, where
  // MobileShell's overflow-x:hidden would otherwise clip them.
  const sidePad = compact ? 12 : 22;

  const stateWord = isRec ? 'Listening' : isAI ? 'Talking' : isThink ? 'Thinking' : 'Tap to talk';
  const stateHint = isRec ? 'Tap to send' : isAI ? 'Tap to silence' : isThink ? (holdMusicMuted ? 'Tap for music' : 'Tap to mute music') : '';
  const btnLabel = isRec
    ? 'TAP TO STOP'
    : isAI
      ? 'TAP TO SILENCE'
      : isThink
        ? 'THINKING…'
        : 'TAP TO TALK';

  const caption = pickCaption({
    state: displayState,
    stateColor,
    liveText: manualReplay?.text ?? liveText,
    isTranscribing: replayActive ? false : isTranscribing,
    lastTurn: replayActive ? null : (lastTurn ?? restoredLastTurn),
    accentRec: accentCfg.rec,
  });

  const showHoldMusicTrack = displayState === 'thinking' && holdMusicTrack;
  const trackLabel = showHoldMusicTrack ? holdMusicTrackLabel(holdMusicTrack) : null;

  const triggerPrimaryVoiceAction = useCallback(() => {
    if (displayState === 'thinking') {
      setHoldMusicMuted(!getHoldMusicMuted());
      return;
    }
    displayTap();
  }, [displayState, displayTap]);

  useMediaSessionPttTrigger({
    onTrigger: triggerPrimaryVoiceAction,
    state: displayState,
    holdMusicMuted,
    sessionLabel: headerLabel,
  });

  const replayEnabled = !!onReplay && canReplay;
  const rootRef = useRef<HTMLDivElement>(null);
  const [pressed, setPressed] = useState(false);
  const scene = useSceneLayout(rootRef, dashboardHeight);

  return (
    <div
      ref={rootRef}
      style={{
        position: 'relative',
        height: '100%',
        width: '100%',
        minWidth: 0,
        overflow: 'hidden',
        background: HIFI.bg,
        color: HIFI.ink,
        fontFamily: baseFont,
      }}
    >
      <NightDriveScene
        layout={scene}
        state={displayState}
        color={stateColor}
        intensities={displayIntensities}
        muted={holdMusicMuted}
      />

      {/* header — session name left, settings right */}
      <div
        style={{
          position: 'absolute',
          top: 6,
          left: sidePad,
          right: sidePad,
          height: HEADER_HEIGHT - 6,
          display: 'flex',
          alignItems: 'center',
          gap: 8,
        }}
      >
        <div
          style={{
            flex: 1,
            minWidth: 0,
            fontFamily: HIFI.fonts.mono,
            fontSize: 17,
            fontWeight: 600,
            color: HIFI.ink2,
            overflow: 'hidden',
            textOverflow: 'ellipsis',
            whiteSpace: 'nowrap',
          }}
        >
          {headerLabel}
        </div>
        {onSettings && (
          <button
            onClick={onSettings}
            style={{
              width: 48,
              height: 48,
              borderRadius: 0,
              background: 'transparent',
              border: 'none',
              color: HIFI.ink2,
              cursor: 'pointer',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              flexShrink: 0,
              boxSizing: 'border-box',
              appearance: 'none',
              WebkitAppearance: 'none',
              padding: 0,
              lineHeight: 1,
            }}
            aria-label="Settings"
          >
            <svg width="33" height="33" viewBox="0 0 11 11" shapeRendering="crispEdges" aria-hidden="true">
              <path fill="currentColor" fillRule="evenodd" d="M4 0h3v1h1v1h1V1h1v1h-1v1h1v1h1v3h-1v1h-1v1h1v1h-1V9H8v1H7v1H4v-1H3V9H2v1H1V9h1V8H1V7H0V4h1V3h1V2H1V1h1v1h1V1h1zM4 4v3h3V4z" />
            </svg>
          </button>
        )}
      </div>

      {/* caption — fills the sky above Clawkie; long text scrolls inside it */}
      <div
        style={{
          position: 'absolute',
          top: HEADER_HEIGHT,
          left: sidePad + 6,
          right: sidePad + 6,
          height: wholeLines(Math.max(96, (scene.top - 5) * scene.cell - HEADER_HEIGHT), compact),
        }}
      >
        <Caption
          caption={caption}
          baseFont={baseFont}
          error={error}
          daemonConnected={daemonConnected}
          hasRtcClient={rtc.hasClient}
          rtcStatus={rtc.status}
          canRetryConnection={rtc.canRetryConnection}
          onRetryConnection={rtc.retryConnection}
          compact={compact}
        />
      </div>

      <PTTButton
        onTap={triggerPrimaryVoiceAction}
        onToggleHoldMusicMuted={triggerPrimaryVoiceAction}
        onPressedChange={setPressed}
        holdMusicMuted={holdMusicMuted}
        state={displayState}
        label={btnLabel}
        layout={scene}
      />

      {debugMode && (
        <div style={{ position: 'absolute', left: sidePad, right: sidePad, top: HEADER_HEIGHT, background: HIFI.bg }}>
        <AudioDebugPanel
          baseFont={baseFont}
          compact={compact}
          state={displayState}
          rtcStatus={rtc.status}
        />
        </div>
      )}


      {/* dashboard — what a tap does right now, in words you can read at a glance, over three keys */}
      <div
        style={{
          position: 'absolute',
          left: CORNER,
          right: CORNER,
          bottom: 0,
          height: scene.dashPx - 14,
          margin: '0 auto',
          maxWidth: 560,
          paddingBottom: CORNER,
          boxSizing: 'border-box',
          display: 'flex',
          flexDirection: 'column',
          justifyContent: 'space-between',
        }}
      >
        {/* The talk key. The real button is PTTButton, which covers this and Clawkie above it. */}
        <div
          className={`talk-key talk-key-${displayState}${pressed || displayState === 'recording' ? ' talk-key-down' : ''}`}
          style={{ height: scene.dashPx - 102, color: displayState === 'ai' || displayState === 'thinking' ? stateColor : undefined }}
        >
          <PixelGlyph
            name={displayState === 'idle' ? 'mic' : displayState === 'thinking' ? (holdMusicMuted ? 'muted' : 'note') : 'stop'}
            size={compact ? 56 : 63}
          />
          <div>
            <strong>{stateWord}</strong>
            {(trackLabel || stateHint) && <span>{trackLabel ? `♪ ${trackLabel}` : stateHint}</span>}
          </div>
        </div>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 10 }}>
        <FooterButton
          label="Replay"
          onClick={replayEnabled ? onReplay : undefined}
          compact={compact}
        />
        <FooterButton
          label={activeSessionFavorite ? 'Starred' : 'Star'}
          ariaLabel={
            favoriteSessionTarget
              ? activeSessionFavorite
                ? 'Unfavorite session'
                : 'Favorite session'
              : 'Favorite session unavailable'
          }
          ariaPressed={favoriteSessionTarget ? activeSessionFavorite : undefined}
          onClick={favoriteSessionTarget ? () => rtc.toggleRecentSessionFavorite(favoriteSessionTarget) : undefined}
          compact={compact}
        />
        <FooterButton
          label="Sessions"
          ariaLabel="Sessions"
          onClick={onSessions}
          compact={compact}
        />
        </div>
      </div>
    </div>
  );
}


const REPLAY_FALLBACK_INTENSITIES = [
  0.18, 0.28, 0.44, 0.62, 0.5, 0.34, 0.24,
  0.2, 0.3, 0.48, 0.66, 0.52, 0.36, 0.26,
  0.26, 0.36, 0.52, 0.66, 0.48, 0.3, 0.2,
  0.24, 0.34, 0.5, 0.62, 0.44, 0.28, 0.18,
];

type ExtendedMediaSessionAction = MediaSessionAction | 'togglemicrophone';

type MicrophoneAwareMediaSession = MediaSession & {
  setMicrophoneActive?: (active: boolean) => void | Promise<void>;
};

const MEDIA_SESSION_PTT_ACTIONS: readonly MediaSessionAction[] = ['play', 'pause', 'stop'];
const MEDIA_SESSION_MIC_ACTIONS: readonly ExtendedMediaSessionAction[] = ['togglemicrophone'];
const DOCUMENT_MEDIA_KEY_CODES = new Set(['MediaPlayPause', 'MediaStop', 'AudioVolumeMute']);

const MEDIA_SESSION_ARTWORK: MediaImage[] = [
  { src: '/icons/icon-192x192.png', sizes: '192x192', type: 'image/png' },
  { src: '/icons/icon-512x512.png', sizes: '512x512', type: 'image/png' },
];

// Chrome/Android caveat: metadata, playbackState, microphone-active state, and
// media-key fallbacks are standards-based hints. First/headset delivery still depends on Chrome/Android routing;
// do not add hidden/silent audio keepalives to fake that state. Recording now
// advertises microphone activity and supports mic-toggle, stop, and media-key
// routes when the browser delivers them.

interface MediaSessionPttConfig {
  onTrigger: () => void;
  state: DrivingState;
  holdMusicMuted: boolean;
  sessionLabel: string;
}

function useMediaSessionPttTrigger({
  onTrigger,
  state,
  holdMusicMuted,
  sessionLabel,
}: MediaSessionPttConfig): void {
  useEffect(() => {
    const mediaSession = navigator.mediaSession;
    if (!mediaSession) return;

    writeMediaSessionMetadata(mediaSession, sessionLabel);
    writeMediaSessionPlaybackState(mediaSession, mediaSessionPlaybackStateForDriving(state, holdMusicMuted));
    writeMediaSessionMicrophoneActive(mediaSession, state === 'recording');

    if (typeof mediaSession.setActionHandler !== 'function') {
      return () => {
        writeMediaSessionPlaybackState(mediaSession, 'none');
        writeMediaSessionMicrophoneActive(mediaSession, false);
      };
    }

    for (const action of MEDIA_SESSION_PTT_ACTIONS) {
      setMediaSessionActionHandler(mediaSession, action, onTrigger);
    }

    if (state === 'recording') {
      for (const action of MEDIA_SESSION_MIC_ACTIONS) {
        setMediaSessionActionHandler(mediaSession, action, onTrigger);
      }
    }

    return () => {
      for (const action of MEDIA_SESSION_PTT_ACTIONS) {
        setMediaSessionActionHandler(mediaSession, action, null);
      }
      for (const action of MEDIA_SESSION_MIC_ACTIONS) {
        setMediaSessionActionHandler(mediaSession, action, null);
      }
      writeMediaSessionPlaybackState(mediaSession, 'none');
      writeMediaSessionMicrophoneActive(mediaSession, false);
    };
  }, [holdMusicMuted, onTrigger, sessionLabel, state]);

  useEffect(() => {
    if (state !== 'recording') return;

    const handleKeyDown = (event: KeyboardEvent) => {
      if (isEditableKeyboardTarget(event.target)) return;
      if (!isDocumentMediaKey(event)) return;

      event.preventDefault();
      onTrigger();
    };

    document.addEventListener('keydown', handleKeyDown);
    return () => document.removeEventListener('keydown', handleKeyDown);
  }, [onTrigger, state]);
}

function setMediaSessionActionHandler(
  mediaSession: MediaSession,
  action: ExtendedMediaSessionAction,
  handler: MediaSessionActionHandler | null,
): void {
  try {
    mediaSession.setActionHandler(action as MediaSessionAction, handler);
  } catch {
    // Browsers may expose MediaSession while rejecting individual actions.
  }
}

function writeMediaSessionMetadata(mediaSession: MediaSession, sessionLabel: string): void {
  if (typeof window.MediaMetadata !== 'function') return;

  try {
    mediaSession.metadata = new window.MediaMetadata({
      title: 'Clawkie Talkie',
      artist: trimString(sessionLabel) || 'Voice session',
      album: 'OpenClaw voice session',
      artwork: MEDIA_SESSION_ARTWORK,
    });
  } catch {
    // Metadata is optional; keep headset controls alive if a browser rejects it.
  }
}

function mediaSessionPlaybackStateForDriving(
  state: DrivingState,
  holdMusicMuted: boolean,
): MediaSessionPlaybackState {
  if (state === 'ai') return 'playing';
  if (state === 'thinking' && !holdMusicMuted) return 'playing';
  return 'paused';
}

function writeMediaSessionPlaybackState(
  mediaSession: MediaSession,
  playbackState: MediaSessionPlaybackState,
): void {
  try {
    mediaSession.playbackState = playbackState;
  } catch {
    // Playback state is advisory and not supported consistently across browsers.
  }
}

function writeMediaSessionMicrophoneActive(mediaSession: MediaSession, active: boolean): void {
  const setMicrophoneActive = (mediaSession as MicrophoneAwareMediaSession).setMicrophoneActive;
  if (typeof setMicrophoneActive !== 'function') return;

  try {
    void Promise.resolve(setMicrophoneActive.call(mediaSession, active)).catch(() => {
      // setMicrophoneActive is best-effort and may reject on unsupported platforms.
    });
  } catch {
    // Best-effort only; unsupported microphone state must not break recording.
  }
}

function isDocumentMediaKey(event: KeyboardEvent): boolean {
  return DOCUMENT_MEDIA_KEY_CODES.has(event.code) || DOCUMENT_MEDIA_KEY_CODES.has(event.key);
}

function isEditableKeyboardTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false;
  if (target instanceof HTMLElement && target.isContentEditable) return true;
  return Boolean(
    target.closest('input, textarea, select, [contenteditable=""], [contenteditable="true"], [role="textbox"]'),
  );
}

function useReplayDisplayIntensities(
  replayActive: boolean,
  analyser: AnalyserNode | null,
  loopIntensities: number[],
): number[] {
  const [replayIntensities, setReplayIntensities] = useState<number[]>(REPLAY_FALLBACK_INTENSITIES);

  useEffect(() => {
    if (!replayActive) return;
    if (!analyser) {
      setReplayIntensities(REPLAY_FALLBACK_INTENSITIES);
      return;
    }
    const bins = new Uint8Array(analyser.frequencyBinCount);
    let raf = 0;
    const tick = () => {
      analyser.getByteFrequencyData(bins);
      const barCount = REPLAY_FALLBACK_INTENSITIES.length;
      const next = Array.from({ length: barCount }, (_, index) => {
        const start = Math.floor((index / barCount) * bins.length);
        const end = Math.max(start + 1, Math.floor(((index + 1) / barCount) * bins.length));
        let total = 0;
        for (let i = start; i < end; i += 1) total += bins[i] ?? 0;
        const average = total / (end - start || 1);
        return Math.max(0.12, Math.min(1, average / 255));
      });
      setReplayIntensities(next);
      raf = window.requestAnimationFrame(tick);
    };
    raf = window.requestAnimationFrame(tick);
    return () => window.cancelAnimationFrame(raf);
  }, [analyser, replayActive]);

  return replayActive ? replayIntensities : loopIntensities;
}


function useDebugMode(): boolean {
  const [enabled] = useState(() => {
    if (typeof window === 'undefined') return false;
    return new URLSearchParams(window.location.search).get('debug') === 'true';
  });
  return enabled;
}

interface DebugSnapshot {
  remoteTts: ReturnType<typeof getRemoteTtsAudioDebugSnapshot>;
}

function readDebugSnapshot(): DebugSnapshot {
  return {
    remoteTts: getRemoteTtsAudioDebugSnapshot(),
  };
}

function AudioDebugPanel({
  baseFont,
  compact,
  state,
  rtcStatus,
}: {
  baseFont: string;
  compact: boolean;
  state: DrivingState;
  rtcStatus: string;
}) {
  const [snapshot, setSnapshot] = useState<DebugSnapshot>(() => readDebugSnapshot());

  useEffect(() => {
    const timer = window.setInterval(() => setSnapshot(readDebugSnapshot()), 500);
    return () => window.clearInterval(timer);
  }, []);

  const remoteRows = [
    ['present', boolLabel(snapshot.remoteTts.present)],
    ['paused', nullableBoolLabel(snapshot.remoteTts.paused)],
    ['currentTime', formatNumber(snapshot.remoteTts.currentTime)],
    ['readyState', formatNullable(snapshot.remoteTts.readyState)],
    ['srcObject', formatRemoteSrcObject(snapshot.remoteTts.srcObject)],
    ['src', formatSrc(snapshot.remoteTts.src)],
    ['drivingState', state],
    ['rtc', rtcStatus],
    ['sttChunking', formatSttChunking()],
  ];

  return (
    <section
      style={{
        minWidth: 0,
        maxWidth: '100%',
        borderTop: `1px solid ${HIFI.stroke}`,
        paddingTop: compact ? 7 : 9,
        overflow: 'hidden',
        color: HIFI.ink2,
      }}
      aria-label="Audio debug"
    >
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 8,
          marginBottom: 6,
          fontFamily: HIFI.fonts.mono,
          fontSize: 10,
          fontWeight: 700,
          letterSpacing: 1.2,
          color: HIFI.ink,
        }}
      >
        <span>AUDIO DEBUG</span>
        <span style={{ color: snapshot.remoteTts.present ? HIFI.ai : HIFI.ink3 }}>
          REMOTE TTS {snapshot.remoteTts.present ? 'READY' : 'WAITING'}
        </span>
      </div>

      <div
        style={{
          display: 'grid',
          gridTemplateColumns: '1fr',
          gap: compact ? 5 : 8,
          maxHeight: compact ? 118 : 132,
          overflowY: 'auto',
          paddingRight: 4,
          fontFamily: baseFont,
        }}
      >
        <DebugGroup title="remoteTtsAudio" rows={remoteRows} />
      </div>
    </section>
  );
}

function DebugGroup({ title, rows }: { title: string; rows: string[][] }) {
  return (
    <div style={{ minWidth: 0 }}>
      <div
        style={{
          fontFamily: HIFI.fonts.mono,
          fontSize: 9,
          fontWeight: 700,
          letterSpacing: 1,
          color: HIFI.ink3,
          marginBottom: 3,
        }}
      >
        {title}
      </div>
      {rows.map(([label, value]) => (
        <div
          key={label}
          style={{
            display: 'grid',
            gridTemplateColumns: '82px minmax(0, 1fr)',
            gap: 6,
            minWidth: 0,
            fontSize: 10,
            lineHeight: 1.28,
            marginBottom: 2,
          }}
        >
          <span style={{ color: HIFI.ink4, overflow: 'hidden', textOverflow: 'ellipsis' }}>
            {label}
          </span>
          <span
            style={{
              color: HIFI.ink2,
              minWidth: 0,
              overflow: 'hidden',
              textOverflow: 'ellipsis',
              whiteSpace: 'nowrap',
            }}
            title={value}
          >
            {value}
          </span>
        </div>
      ))}
    </div>
  );
}

export function formatSttChunking(
  cfg: { chunkMs: number; chunkBytes: number } | null = readSttChunkConfigFromLocation(),
): string {
  if (!cfg) return 'default';
  return `${cfg.chunkMs}ms ~${cfg.chunkBytes}B`;
}

function boolLabel(value: boolean): string {
  return value ? 'true' : 'false';
}

function nullableBoolLabel(value: boolean | null): string {
  return value === null ? 'n/a' : boolLabel(value);
}

function formatNullable(value: string | number | null): string {
  return value === null ? 'n/a' : String(value);
}

function formatNumber(value: number | null): string {
  return value === null ? 'n/a' : value.toFixed(2);
}

function formatSrc(src: string | null): string {
  if (!src) return 'none';
  if (src.length <= 58) return src;
  return `${src.slice(0, 46)}... (${src.length} chars)`;
}

function formatRemoteSrcObject(
  srcObject: ReturnType<typeof getRemoteTtsAudioDebugSnapshot>['srcObject'],
): string {
  if (!srcObject) return 'none';
  const tracks = srcObject.audioTrackStates.length ? ` ${srcObject.audioTrackStates.join(',')}` : '';
  return `${srcObject.type} audio=${srcObject.audioTrackCount ?? 'n/a'} live=${
    srcObject.liveAudioTrackCount ?? 'n/a'
  }${tracks}`;
}

interface CaptionData {
  label: string;
  color: string;
  text: string | null;
  live: boolean;
}

const LIVE_USER_CAPTION_LABEL = 'YOU · LIVE';
const AI_RESPONSE_CAPTION_LABEL = 'AI · READING ALOUD';
const DEFAULT_DRIVING_CAPTION_FONT_SIZE = 32;
const COMPACT_DRIVING_CAPTION_FONT_SIZE = 28;
const DEFAULT_DRIVING_CAPTION_METRICS = {
  fontSize: DEFAULT_DRIVING_CAPTION_FONT_SIZE,
  lineHeight: 1.5,
  caretHeight: DEFAULT_DRIVING_CAPTION_FONT_SIZE,
};
const COMPACT_DRIVING_CAPTION_METRICS = {
  fontSize: COMPACT_DRIVING_CAPTION_FONT_SIZE,
  lineHeight: 1.28,
  caretHeight: COMPACT_DRIVING_CAPTION_FONT_SIZE,
};
const AI_RESPONSE_AUTOSCROLL_WPM = 175;
const AI_RESPONSE_AUTOSCROLL_START_WORDS = 18;
const AI_RESPONSE_AUTOSCROLL_INTERVAL_MS = 250;
const AI_RESPONSE_AUTOSCROLL_VIEWPORT_ANCHOR = 0.38;
const AI_RESPONSE_AUTOSCROLL_EASING = 0.3;
const DEFAULT_AI_RESPONSE_AUTOSCROLL_METRICS = {
  wpm: AI_RESPONSE_AUTOSCROLL_WPM,
  startWords: AI_RESPONSE_AUTOSCROLL_START_WORDS,
  intervalMs: AI_RESPONSE_AUTOSCROLL_INTERVAL_MS,
  viewportAnchor: AI_RESPONSE_AUTOSCROLL_VIEWPORT_ANCHOR,
  easing: AI_RESPONSE_AUTOSCROLL_EASING,
};
const COMPACT_AI_RESPONSE_AUTOSCROLL_METRICS = {
  wpm: 135,
  startWords: AI_RESPONSE_AUTOSCROLL_START_WORDS,
  intervalMs: AI_RESPONSE_AUTOSCROLL_INTERVAL_MS,
  viewportAnchor: 0.5,
  easing: 0.22,
};
const PROGRAMMATIC_SCROLL_GRACE_MS = 120;

function pickCaption({
  state,
  stateColor,
  liveText,
  isTranscribing,
  lastTurn,
  accentRec,
}: {
  state: DrivingState;
  stateColor: string;
  liveText: string;
  isTranscribing: boolean;
  lastTurn: { who: 'user' | 'ai'; text: string } | null;
  accentRec: string;
}): CaptionData {
  if (state === 'recording') {
    return {
      label: LIVE_USER_CAPTION_LABEL,
      color: accentRec,
      // liveText is populated by daemon STT progress when available.
      text: liveText || null,
      live: true,
    };
  }
  if (state === 'ai') {
    return { label: AI_RESPONSE_CAPTION_LABEL, color: stateColor, text: liveText || null, live: true };
  }
  if (state === 'thinking') {
    return {
      label: isTranscribing ? 'TRANSCRIBING · OPENCLAW' : 'THINKING',
      color: stateColor,
      text: liveText || null,
      live: isTranscribing,
    };
  }
  if (lastTurn) {
    return {
      label: lastTurn.who === 'user' ? 'YOU · LAST' : 'AI · LAST',
      color: HIFI.ink3,
      text: lastTurn.text || null,
      live: false,
    };
  }
  return {
    label: 'READY',
    color: HIFI.ink3,
    text: null,
    live: false,
  };
}

function buildHeaderLabel(activeSession?: RecentSession): string {
  const displayLabel = trimString(activeSession?.displayLabel);
  const agent = trimString(activeSession?.agent);
  if (displayLabel && agent) return `${agent} - ${displayLabel}`;
  if (displayLabel) return displayLabel;
  if (agent) return agent;
  return 'VOICE SESSION';
}

function trimString(value: unknown): string {
  return typeof value === 'string' ? value.trim() : '';
}

function Caption({
  caption,
  baseFont,
  error,
  daemonConnected,
  hasRtcClient,
  rtcStatus,
  canRetryConnection,
  onRetryConnection,
  compact = false,
}: {
  caption: CaptionData;
  baseFont: string;
  error: string | null;
  daemonConnected: boolean;
  hasRtcClient: boolean;
  rtcStatus: string;
  canRetryConnection: boolean;
  onRetryConnection: () => void;
  compact?: boolean;
}) {
  // Everything (STT, chat, TTS) terminates on the daemon. Surface the
  // daemon connection state first, then whatever runtime error the loop
  // reports.
  const isDaemonBlocker =
    !daemonConnected && (error === 'daemon_not_connected' || !hasRtcClient || rtcStatus !== 'open');
  const errorMessage = isDaemonBlocker
    ? hasRtcClient
      ? `CONNECTING TO DAEMON · ${rtcStatus.toUpperCase()}`
      : 'NO DAEMON — OPEN A DAEMON JOIN URL TO ENABLE TRANSCRIPTION'
    : error
      ? errorLabelFor(error)
      : null;

  const scrollRef = useRef<HTMLDivElement | null>(null);
  const lastAiResponseTextRef = useRef<string | null>(null);
  const lastLiveUserTextRef = useRef<string | null>(null);
  const captionFontMetrics = compact ? COMPACT_DRIVING_CAPTION_METRICS : DEFAULT_DRIVING_CAPTION_METRICS;
  const aiResponseAutoscrollMetrics = compact
    ? COMPACT_AI_RESPONSE_AUTOSCROLL_METRICS
    : DEFAULT_AI_RESPONSE_AUTOSCROLL_METRICS;
  const autoScrollDisabledForResponseRef = useRef(false);
  const autoScrollDisabledForLiveUserRef = useRef(false);
  const programmaticScrollRef = useRef(false);
  const programmaticScrollClearTimerRef = useRef<number | null>(null);
  const isAiResponseCaption = caption.label === AI_RESPONSE_CAPTION_LABEL;
  const isLiveUserCaption = caption.label === LIVE_USER_CAPTION_LABEL;

  const setProgrammaticScrollTop = useCallback((el: HTMLDivElement, scrollTop: number) => {
    programmaticScrollRef.current = true;
    el.scrollTop = scrollTop;
    if (programmaticScrollClearTimerRef.current !== null) {
      window.clearTimeout(programmaticScrollClearTimerRef.current);
    }
    programmaticScrollClearTimerRef.current = window.setTimeout(() => {
      programmaticScrollRef.current = false;
      programmaticScrollClearTimerRef.current = null;
    }, PROGRAMMATIC_SCROLL_GRACE_MS);
  }, []);

  useEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    const handleScroll = () => {
      if (programmaticScrollRef.current) return;
      if (!caption.live) return;
      if (isAiResponseCaption) autoScrollDisabledForResponseRef.current = true;
      if (isLiveUserCaption) autoScrollDisabledForLiveUserRef.current = true;
    };
    el.addEventListener('scroll', handleScroll, { passive: true });
    return () => el.removeEventListener('scroll', handleScroll);
  }, [caption.live, isAiResponseCaption, isLiveUserCaption]);

  useEffect(() => {
    const el = scrollRef.current;
    if (!el || (!isAiResponseCaption && !isLiveUserCaption) || !caption.live) return;
    const handleUserScrollIntent = () => {
      if (isAiResponseCaption) autoScrollDisabledForResponseRef.current = true;
      if (isLiveUserCaption) autoScrollDisabledForLiveUserRef.current = true;
    };
    el.addEventListener('wheel', handleUserScrollIntent, { passive: true });
    el.addEventListener('touchstart', handleUserScrollIntent, { passive: true });
    el.addEventListener('pointerdown', handleUserScrollIntent, { passive: true });
    el.addEventListener('keydown', handleUserScrollIntent);
    return () => {
      el.removeEventListener('wheel', handleUserScrollIntent);
      el.removeEventListener('touchstart', handleUserScrollIntent);
      el.removeEventListener('pointerdown', handleUserScrollIntent);
      el.removeEventListener('keydown', handleUserScrollIntent);
    };
  }, [caption.live, isAiResponseCaption, isLiveUserCaption]);

  useEffect(() => {
    return () => {
      if (programmaticScrollClearTimerRef.current !== null) {
        window.clearTimeout(programmaticScrollClearTimerRef.current);
        programmaticScrollClearTimerRef.current = null;
      }
    };
  }, []);

  useEffect(() => {
    if (!isAiResponseCaption) {
      lastAiResponseTextRef.current = null;
      autoScrollDisabledForResponseRef.current = false;
      return;
    }
    const responseText = caption.text ?? '';
    if (lastAiResponseTextRef.current === responseText) return;
    lastAiResponseTextRef.current = responseText;
    autoScrollDisabledForResponseRef.current = false;
    const el = scrollRef.current;
    if (!el) return;
    setProgrammaticScrollTop(el, 0);
  }, [isAiResponseCaption, caption.text, setProgrammaticScrollTop]);

  useEffect(() => {
    if (!isLiveUserCaption || !caption.live) {
      lastLiveUserTextRef.current = null;
      autoScrollDisabledForLiveUserRef.current = false;
      return;
    }

    const liveUserText = caption.text ?? '';
    // Treat only entry into the live-user caption as a new capture. STT
    // partials may shrink while correcting the same recording, and that
    // must not override a user's manual scroll opt-out.
    const isNewLiveUserCapture = lastLiveUserTextRef.current === null;

    if (isNewLiveUserCapture) {
      autoScrollDisabledForLiveUserRef.current = false;
    }
    lastLiveUserTextRef.current = liveUserText;

    if (!caption.text || autoScrollDisabledForLiveUserRef.current) return;
    const el = scrollRef.current;
    if (!el || el.scrollHeight <= el.clientHeight) return;
    setProgrammaticScrollTop(el, el.scrollHeight - el.clientHeight);
  }, [caption.live, caption.text, isLiveUserCaption, setProgrammaticScrollTop]);

  useEffect(() => {
    if (!isAiResponseCaption || !caption.live || !caption.text) return;
    const totalWords = countWords(caption.text);
    if (totalWords <= aiResponseAutoscrollMetrics.startWords) return;
    const startedAtMs = Date.now();
    const interval = window.setInterval(() => {
      if (autoScrollDisabledForResponseRef.current) {
        window.clearInterval(interval);
        return;
      }
      const el = scrollRef.current;
      if (!el || el.scrollHeight <= el.clientHeight) return;

      const elapsedMs = Date.now() - startedAtMs;
      const estimatedWordsSpoken = (elapsedMs / 60000) * aiResponseAutoscrollMetrics.wpm;
      if (estimatedWordsSpoken < aiResponseAutoscrollMetrics.startWords) return;

      const maxScrollTop = el.scrollHeight - el.clientHeight;
      const readingProgress = Math.min(estimatedWordsSpoken / totalWords, 1);
      const approximateReadingY = readingProgress * el.scrollHeight;
      const targetScrollTop = clamp(
        approximateReadingY - el.clientHeight * aiResponseAutoscrollMetrics.viewportAnchor,
        0,
        maxScrollTop,
      );
      if (targetScrollTop <= el.scrollTop) return;

      const easedScrollTop = el.scrollTop + (targetScrollTop - el.scrollTop) * aiResponseAutoscrollMetrics.easing;
      setProgrammaticScrollTop(el, Math.min(targetScrollTop, easedScrollTop));
    }, aiResponseAutoscrollMetrics.intervalMs);
    return () => window.clearInterval(interval);
  }, [caption.live, caption.text, isAiResponseCaption, aiResponseAutoscrollMetrics, setProgrammaticScrollTop]);

  return (
    <div
      style={{
        display: 'flex',
        flexDirection: 'column',
        minWidth: 0,
        minHeight: 0,
        height: '100%',
        overflow: 'hidden',
      }}
    >
      <div
        ref={scrollRef}
        className="transcript-scroll"
        style={{
          fontSize: captionFontMetrics.fontSize,
          lineHeight: captionFontMetrics.lineHeight,
          color: HIFI.ink,
          fontWeight: 500,
          fontFamily: baseFont,
          wordBreak: 'break-word',
          flex: '1 1 auto',
          minHeight: 0,
          overflowY: 'auto',
        }}
      >
        {caption.text}
        {caption.live && caption.text && (
          <span
            style={{
              display: 'inline-block',
              width: 8,
              height: captionFontMetrics.caretHeight,
              background: caption.color,
              marginLeft: 2,
              verticalAlign: 'text-bottom',
              animation: 'caret 0.9s step-end infinite',
            }}
          />
        )}
      </div>
      {errorMessage && (
        <div
          style={{
            marginTop: 10,
            display: 'flex',
            alignItems: 'center',
            gap: 8,
            minWidth: 0,
            maxWidth: '100%',
            flexShrink: 0,
          }}
        >
          <div
            style={{
              fontFamily: HIFI.fonts.mono,
              fontSize: 15,
              color: '#ff7a7a',
              fontWeight: 600,
              minWidth: 0,
              maxWidth: '100%',
              maxHeight: 60,
              overflow: 'hidden',
              overflowWrap: 'anywhere',
              wordBreak: 'break-word',
              flex: '1 1 auto',
            }}
          >
            {errorMessage}
          </div>
          {canRetryConnection && onRetryConnection && (
            <button
              type="button"
              onClick={onRetryConnection}
              style={{
                border: `1px solid ${HIFI.accents.red.rec}66`,
                borderRadius: 0,
                background: `${HIFI.accents.red.rec}14`,
                color: HIFI.accents.red.rec,
                cursor: 'pointer',
                fontFamily: HIFI.fonts.mono,
                fontSize: 15,
                fontWeight: 700,
                padding: compact ? '6px 8px' : '7px 10px',
                flexShrink: 0,
              }}
            >
              RECONNECT
            </button>
          )}
        </div>
      )}
    </div>
  );
}

function countWords(text: string): number {
  return text.trim().split(/\s+/).filter(Boolean).length;
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max);
}

function errorLabelFor(code: string): string {
  if (code === 'daemon_not_connected') return 'DAEMON NOT CONNECTED';
  if (code === 'mic_denied') return 'MIC PERMISSION DENIED';
  if (code === 'empty_transcript') return 'NO SPEECH DETECTED — TRY AGAIN';
  if (code === 'empty_audio') return 'NO AUDIO CAPTURED — TRY AGAIN';
  if (code === 'media_recorder_unsupported')
    return 'AUDIO CAPTURE UNSUPPORTED ON THIS BROWSER';
  if (code === 'audio_unsupported') return 'AUDIO PLAYBACK UNSUPPORTED ON THIS BROWSER';
  // Daemon-originated codes from transcription / chat / TTS upstreams.
  if (code === 'openclaw_infer_stt_failed') return 'INFER ERROR · OPENCLAW INFER STT FAILED';
  // TTS failures arrive after the reply text was already generated and saved
  // to the thread. Frame this as a non-fatal audio-only problem instead of a
  // generic voice failure so the visible reply text on screen is the answer
  // to the user's question.
  if (code.startsWith('openclaw_infer_tts_failed')) return 'AUDIO UNAVAILABLE · REPLY IS IN THE THREAD';
  if (code === 'openclaw_auth_unavailable') return 'REPLY ERROR · OPENCLAW AUTH UNAVAILABLE';
  if (code.startsWith('xai_http_')) return `DAEMON · XAI ${code.replace('xai_http_', 'HTTP ')}`;
  if (code === 'xai_empty_reply') return 'DAEMON · XAI EMPTY REPLY';
  return `VOICE ERROR · ${code}`;
}

/** Rounds the caption down to whole lines, so the last one is never sliced in half. */
function wholeLines(height: number, compact: boolean): number {
  const metrics = compact ? COMPACT_DRIVING_CAPTION_METRICS : DEFAULT_DRIVING_CAPTION_METRICS;
  const line = metrics.fontSize * metrics.lineHeight;
  return Math.max(2, Math.floor(height / line)) * line;
}

/** Covers the talk key and Clawkie above it: a tap on either works, so you never have to aim while driving. */
function PTTButton({
  onTap,
  onToggleHoldMusicMuted,
  onPressedChange,
  holdMusicMuted,
  state,
  label,
  layout,
}: {
  onTap: () => void;
  onToggleHoldMusicMuted: () => void;
  onPressedChange: (pressed: boolean) => void;
  holdMusicMuted: boolean;
  state: DrivingState;
  label: string;
  layout: SceneLayout;
}) {
  const clickHandledByPointerRef = useRef(false);
  const disabled = state === 'thinking';
  const isThink = state === 'thinking';
  const press = onPressedChange;

  return (
    <button
      type="button"
      aria-label={
        isThink
          ? holdMusicMuted
            ? 'Unmute hold music'
            : 'Mute hold music'
          : label
      }
      onClick={() => {
        if (isThink) {
          onToggleHoldMusicMuted();
          return;
        }
        if (disabled) return;
        const handledByPointer = clickHandledByPointerRef.current;
        clickHandledByPointerRef.current = false;
        if (!handledByPointer) {
          void unlockDaemonTtsAudio();
          playPttPressTone();
        }
        try {
          navigator.vibrate && navigator.vibrate(18);
        } catch {
          // vibration unsupported — fine
        }
        onTap();
      }}
      onPointerDown={() => {
        if (isThink) {
          press(true);
          return;
        }
        if (disabled) return;
        clickHandledByPointerRef.current = true;
        void unlockDaemonTtsAudio();
        playPttPressTone();
        press(true);
      }}
      onPointerUp={() => press(false)}
      onPointerLeave={() => press(false)}
      onPointerCancel={() => {
        clickHandledByPointerRef.current = false;
        press(false);
      }}
      style={{
        position: 'absolute',
        left: 0,
        right: 0,
        top: (layout.top + 6) * layout.cell,
        // From his claws to the bottom of the talk key, stopping short of the small keys.
        bottom: CORNER + 58 + 6,
        zIndex: 1,
        width: '100%',
        padding: 0,
        background: 'transparent',
        border: 'none',
        cursor: 'pointer',
        WebkitTapHighlightColor: 'transparent',
      }}
    />
  );
}

function FooterButton({
  icon,
  label,
  ariaLabel,
  ariaPressed,
  onClick,
  compact,
}: {
  icon?: string;
  label: string;
  ariaLabel?: string;
  ariaPressed?: boolean;
  onClick?: () => void | Promise<void>;
  compact?: boolean;
}) {
  const disabled = !onClick;
  const selected = ariaPressed === true && !disabled;
  return (
    <button
      onClick={onClick}
      disabled={disabled}
      aria-label={ariaLabel ?? label}
      aria-pressed={ariaPressed}
      style={{
        height: 58,
        width: '100%',
        minWidth: 0,
        boxSizing: 'border-box',
        padding: '0 4px 6px',
        border: `3px solid ${HIFI.bg}`,
        borderRadius: 0,
        background: selected ? HIFI.think : HIFI.surface2,
        color: disabled ? HIFI.ink4 : selected ? HIFI.surface : HIFI.ink,
        boxShadow: `inset 0 3px 0 ${selected ? '#ffffff' : '#4b2f7d'}, inset 0 -6px 0 ${selected ? '#b3a93a' : '#150a26'}`,
        cursor: disabled ? 'default' : 'pointer',
        fontFamily: HIFI.fonts.mono,
        fontSize: compact ? 15 : 17,
        fontWeight: 700,
        whiteSpace: 'nowrap',
      }}
    >
      {icon ? <span aria-hidden="true">{icon} </span> : null}
      {label}
    </button>
  );
}
