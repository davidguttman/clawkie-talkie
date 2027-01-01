import { useEffect, useRef, type ReactNode } from 'react';
import { HIFI } from '../tokens';
import { drawClawkie, drawSky, drawSpeaker, SPEAKER } from './NightDriveScene';

// Every screen that isn't the talk screen: Clawkie peeks over the top of the list, his antenna is the
// connection light, and the keys sit on the dashboard below. Styles are in styles.css.

export type PeekTone = 'ok' | 'busy' | 'bad';

const TONES: Record<PeekTone, string> = { ok: HIFI.ai, busy: HIFI.think, bad: '#ff5a5a' };
const CELL = 4;
const ROWS = 36;

function PeekArt({ tone }: { tone: PeekTone }) {
  const ref = useRef<HTMLCanvasElement>(null);

  useEffect(() => {
    const canvas = ref.current;
    if (!canvas || typeof CanvasRenderingContext2D === 'undefined') return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    const still = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    const started = performance.now();
    const frame = () => {
      const t = still ? 0 : (performance.now() - started) / 1000;
      const cols = Math.max(60, Math.ceil((canvas.parentElement?.clientWidth || 390) / CELL));
      if (canvas.width !== cols) {
        canvas.width = cols;
        canvas.style.width = `${cols * CELL}px`;
      }
      drawSky(ctx, cols, ROWS, 30);
      const lit = tone !== 'busy' || Math.floor(t * 2.5) % 2 === 0;
      // Right of the title; on a wide window he stays beside the centered column.
      const left = Math.round(Math.min(cols - 50, cols / 2 + 46));
      drawClawkie(ctx, left, 3, { antenna: lit ? TONES[tone] : '#3c2a5e', look: tone === 'bad' ? [0, 1] : [-1, 1], sad: tone === 'bad', blink: t % 5 > 4.8, lift: 0 });
      drawSpeaker(ctx, left + SPEAKER.x, 3 + SPEAKER.y, { color: null, level: 0, t });
    };
    frame();
    const timer = window.setInterval(frame, 200);
    return () => window.clearInterval(timer);
  }, [tone]);

  return <canvas ref={ref} width={98} height={ROWS} aria-hidden="true" style={{ height: ROWS * CELL }} />;
}

export function PeekScreen({
  title,
  status,
  tone = 'ok',
  onBack,
  backLabel = 'Back',
  keys,
  children,
}: {
  title: string;
  status?: ReactNode;
  tone?: PeekTone;
  onBack?: () => void;
  backLabel?: string;
  keys?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className="peek-screen">
      <header className="peek">
        <PeekArt tone={tone} />
        <div className="peek-column">
          {onBack && (
            <button type="button" className="peek-back" onClick={onBack} aria-label={backLabel}>
              <svg width="24" height="24" viewBox="0 0 8 8" shapeRendering="crispEdges" aria-hidden="true">
                <path fill="currentColor" d="M3 1h2v1H4v1H3v1h5v1H3v1h1v1h1v1H3V7H2V6H1V5H0V4h1V3h1V2h1z" />
              </svg>
            </button>
          )}
          <h1>{title}</h1>
          {status && (
            <div className="peek-status" role="status" style={{ color: TONES[tone] }}>
              {status}
            </div>
          )}
        </div>
      </header>
      <div className="peek-body">
        <div className="peek-list">{children}</div>
      </div>
      {keys && (
        <div className="peek-dash">
          <div>{keys}</div>
        </div>
      )}
    </div>
  );
}

export function PixelKey({
  children,
  go = false,
  ...props
}: { children: ReactNode; go?: boolean } & React.ButtonHTMLAttributes<HTMLButtonElement>) {
  return (
    <button type="button" {...props} className={go ? 'pixel-key pixel-key-go' : 'pixel-key'}>
      {children}
    </button>
  );
}
