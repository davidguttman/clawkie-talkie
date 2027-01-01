import { useRef } from 'react';
import { NightDriveScene, useSceneLayout } from '../components/NightDriveScene';
import { PixelKey } from '../components/PeekScreen';
import { HIFI } from '../tokens';

// Invalid handoff and runtime failure states surfaced by the voice app.

export type ErrorKind =
  | 'mic_denied'
  | 'offline'
  | 'stt_failed'
  | 'tts_failed'
  | 'bad_session'
  | 'replaced';

interface ErrorDef {
  tone: 'blocked' | 'degraded' | 'info';
  headline: string;
  body: string;
  detail?: string;
  primaryLabel: string;
  primaryAction: 'retry' | 'back' | 'dismiss';
  secondaryLabel?: string;
}

const ERRORS: Record<ErrorKind, ErrorDef> = {
  mic_denied: {
    tone: 'blocked',
    headline: "Can't hear you",
    body: 'Clawkie-Talkie needs microphone access. Enable it in iOS Settings, then come back.',
    primaryLabel: 'Open settings',
    primaryAction: 'dismiss',
    secondaryLabel: 'Not now',
  },
  offline: {
    tone: 'degraded',
    headline: 'No connection',
    body: "We saved what you said. As soon as you're back online, the AI will reply.",
    primaryLabel: 'Try again',
    primaryAction: 'retry',
  },
  stt_failed: {
    tone: 'degraded',
    headline: "Couldn't catch that",
    body: 'Say it again — try to speak closer to the mic and cut engine noise if you can.',
    detail: 'STT error · 504',
    primaryLabel: 'Try again',
    primaryAction: 'retry',
    secondaryLabel: 'Cancel',
  },
  tts_failed: {
    tone: 'info',
    headline: "Can't play audio",
    body: "Your reply is ready — it's in the transcript. Audio playback hit an error; the text is all saved.",
    primaryLabel: 'Read it',
    primaryAction: 'dismiss',
    secondaryLabel: 'Dismiss',
  },
  bad_session: {
    tone: 'blocked',
    headline: 'Clawkie-Talkie can’t join this session',
    body: 'The handoff details are missing or unavailable. Go back to your chat and open the voice link again.',
    primaryLabel: 'Got it',
    primaryAction: 'dismiss',
  },
  replaced: {
    tone: 'blocked',
    headline: 'Opened on another phone',
    body: 'This phone was disconnected because a newer phone joined the same Clawkie-Talkie session.',
    primaryLabel: 'Reload',
    primaryAction: 'retry',
  },
};

const TONE_COLORS = {
  blocked: '#ff7a7a',
  degraded: HIFI.think,
  info: HIFI.ink2,
} as const;

const KEYS_HEIGHT = () => 104;

export function ErrorScreen({
  kind,
  onDismiss,
  onRetry,
  onBack,
}: {
  kind: ErrorKind;
  onDismiss?: () => void;
  onRetry?: () => void;
  onBack?: () => void;
}) {
  const rootRef = useRef<HTMLDivElement>(null);
  const scene = useSceneLayout(rootRef, KEYS_HEIGHT);
  const e = ERRORS[kind];
  if (!e) return null;
  const toneColor = TONE_COLORS[e.tone];

  const primary =
    e.primaryAction === 'retry'
      ? onRetry
      : e.primaryAction === 'back'
        ? onBack
        : onDismiss;

  return (
    <div ref={rootRef} className="trouble">
      <NightDriveScene layout={scene} state="idle" color={toneColor} intensities={[]} muted={false} trouble />
      <div className="trouble-words" style={{ maxHeight: Math.max(120, (scene.top - 1) * scene.cell - 20) }}>
        <h1 style={{ color: toneColor }}>{e.headline}</h1>
        <p>{e.body}</p>
        {e.detail && <p className="trouble-detail">{e.detail}</p>}
      </div>
      <div className="trouble-keys">
        {e.secondaryLabel && <PixelKey onClick={onDismiss}>{e.secondaryLabel}</PixelKey>}
        <PixelKey go onClick={primary}>{e.primaryLabel}</PixelKey>
      </div>
    </div>
  );
}
