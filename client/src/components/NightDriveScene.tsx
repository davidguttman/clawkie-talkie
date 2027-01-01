import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { CLAWKIE_ROWS } from './clawkieSprite';

// The talk screen's world: Clawkie on the dashboard, the highway ahead. Everything is drawn on one grid of
// square cells, so the road, the sky and Clawkie share the same pixel size. Parked when idle; driving when
// the conversation is live. Kept dark, because people really do use this at night in a car.

export type SceneState = 'idle' | 'recording' | 'thinking' | 'ai';

const SPRITE_W = 49;
/** Rows of Clawkie that show above the dashboard; his tail is behind it. */
const SPRITE_VISIBLE = 50;
/** The middle of the speaker on his chest. */
export const SPEAKER = { x: 24, y: 33 };

export interface SceneLayout {
  cell: number;
  cols: number;
  rows: number;
  left: number;
  top: number;
  dash: number;
}

export function layoutScene(width: number, height: number, dashPx: number): SceneLayout {
  const cell = Math.max(3, Math.floor(Math.min(width / 70, height / 150)));
  const cols = Math.ceil(width / cell);
  const rows = Math.ceil(height / cell);
  const dash = Math.floor((height - dashPx) / cell);
  return { cell, cols, rows, left: Math.round((cols - SPRITE_W) / 2), top: dash - SPRITE_VISIBLE, dash };
}

/** dashPx gives the height of the dashboard for a screen of a given height; keep it a stable function. */
export function useSceneLayout(ref: RefObject<HTMLElement>, dashPx: (height: number) => number): SceneLayout & { dashPx: number } {
  const [layout, setLayout] = useState(() => ({ ...layoutScene(390, 844, dashPx(844)), dashPx: dashPx(844) }));
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const measure = () => {
      if (el.clientWidth && el.clientHeight) {
        const dash = dashPx(el.clientHeight);
        setLayout({ ...layoutScene(el.clientWidth, el.clientHeight, dash), dashPx: dash });
      }
    };
    measure();
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, [ref, dashPx]);
  return layout;
}

const SPRITE_COLORS: Record<string, string> = { '#': '#1a0d2e', r: '#f0201f', d: '#a3000c', w: '#ffffff', c: '#5ffbf1' };
export const SCENE_SKY = '#0b0518';
const SUNSET: Array<[string, number]> = [['#1c0a33', 7], ['#330b4d', 5], ['#5c0f6b', 4], ['#96197a', 3], ['#cf3a86', 2], ['#e8a33a', 1]];
/** The pictures on the talk key: 7 by 7, each reaching both sides, so they always center. */
export const GLYPHS: Record<string, string[]> = {
  trouble: ['..###..', '..###..', '..###..', '..###..', '.......', '..###..', '..###..'],
  mic: ['..###..', '..###..', '#.###.#', '#.....#', '.#####.', '...#...', '.#####.'],
  stop: ['#######', '#######', '#######', '#######', '#######', '#######', '#######'],
  note: ['.######', '.######', '.#....#', '.#....#', '.#....#', '##...##', '##...##'],
  muted: ['#.#####', '.#.####', '..#...#', '.#.#..#', '.#..#.#', '##...#.', '##....#'],
};

function pupils(state: SceneState, t: number): [number, number] {
  if (state === 'recording') return [0, 1]; // looking at you
  if (state === 'ai') return [0, -1]; // reading the words above
  if (state === 'thinking') return ([[-1, 0], [0, -1], [1, -1], [0, 1]] as Array<[number, number]>)[Math.floor(t * 2) % 4];
  return [0, 0];
}

interface SceneInput {
  state: SceneState;
  color: string;
  level: number;
  muted: boolean;
  /** Something went wrong: red antenna, sad eyes, and an exclamation mark on his speaker. */
  trouble: boolean;
}

type Ctx = CanvasRenderingContext2D;

function painter(ctx: Ctx) {
  return (x: number, y: number, w: number, h: number, c: string) => {
    ctx.fillStyle = c;
    ctx.fillRect(Math.round(x), Math.round(y), Math.round(w), Math.round(h));
  };
}

export function drawSky(ctx: Ctx, cols: number, rows: number, horizon: number) {
  const px = painter(ctx);
  px(0, 0, cols, rows, SCENE_SKY);
  for (let i = 0; i < 26; i += 1) {
    px((i * 37 + 11) % cols, (i * 23 + 5) % Math.max(1, horizon - 24), 1, 1, i % 4 ? '#2b1a4a' : '#4a3270');
  }
  let y = horizon - SUNSET.reduce((sum, [, h]) => sum + h, 0);
  for (const [c, h] of SUNSET) {
    px(0, y, cols, h, c);
    y += h;
  }
  for (let x = 0; x < cols; x += 1) {
    const peak = Math.round(3 + 4 * Math.abs(((x + 9) % 26) / 13 - 1) + ((x * 7) % 3 === 0 ? 1 : 0));
    px(x, horizon - peak, 1, peak, '#170a2b');
  }
  px(0, horizon, cols, rows - horizon, '#12081f');
}

export interface ClawkiePose {
  antenna: string;
  look: [number, number];
  sad: boolean;
  blink: boolean;
  /** How far his claws are raised, in pixels. */
  lift: number;
}

export function drawClawkie(ctx: Ctx, left: number, top: number, pose: ClawkiePose) {
  const px = painter(ctx);
  CLAWKIE_ROWS.forEach((line, j) => {
    for (let i = 0; i < line.length; i += 1) {
      const c = line[i];
      if (c === '.') continue;
      const claw = j >= 6 && j <= 25 && (i < 15 ? !(j < 15 && i > 10) : i > 34 && !(j < 15 && i < 38));
      const lift = claw ? pose.lift : 0;
      px(left + i, top + j - lift, 1, 1 + (j > 22 ? lift : 0), c === 'c' ? pose.antenna : SPRITE_COLORS[c]);
    }
  });
  for (const eye of [20, 27]) {
    if (pose.blink) px(left + eye - 2, top + 16, 5, 3, '#a3000c');
    else px(left + eye + pose.look[0], top + 17 + pose.look[1], 2, 3, '#1a0d2e');
  }
  if (pose.sad) {
    // heavy lids, lower at the outside
    px(left + 17, top + 15, 7, 2, '#a3000c');
    px(left + 25, top + 15, 7, 2, '#a3000c');
    px(left + 16, top + 17, 3, 1, '#a3000c');
    px(left + 30, top + 17, 3, 1, '#a3000c');
  }
}

/** His chest is a loudspeaker. It moves and lights up with whatever he is playing, and is dark when he is quiet. */
export function drawSpeaker(ctx: Ctx, cx: number, cy: number, look: { color: string | null; level: number; t: number; mark?: string }) {
  const px = painter(ctx);
  const { color, level, t, mark } = look;
  const loud = color ? Math.min(1, 0.25 + level) * (0.45 + 0.55 * Math.abs(Math.sin(t * 9))) : 0;
  for (let dy = -9; dy <= 9; dy += 1) {
    for (let dx = -9; dx <= 9; dx += 1) {
      const d = Math.hypot(dx, dy);
      if (d > 9.4) continue;
      let c: string;
      if (d > 8.4) c = '#1a0d2e';
      else if (d > 7.2) c = dx + dy < -4 ? '#9a84c9' : dx + dy > 5 ? '#33205c' : '#5f4596'; // metal ring
      else {
        const slot = (dy + 10) % 2 === 1;
        const reach = 1.5 + loud * 6.5 * (0.6 + 0.4 * Math.sin(t * 7 + dy * 1.3));
        c = slot ? (color && Math.abs(dx) <= reach ? color : '#3c2a5e') : '#08040f';
      }
      px(cx + dx, cy + dy, 1, 1, c);
    }
  }
  if (!mark) return;
  GLYPHS.trouble.forEach((line, y) => {
    for (let x = 0; x < 7; x += 1) if (line[x] === '#') px(cx - 3 + x, cy - 3 + y, 1, 1, mark);
  });
}

function draw(ctx: CanvasRenderingContext2D, layout: SceneLayout, input: SceneInput, t: number, road: number) {
  const { cols, rows, left, top, dash } = layout;
  const { state, color, level, muted, trouble } = input;
  const live = state !== 'idle';
  const px = painter(ctx);
  const horizon = top + 27;

  drawSky(ctx, cols, rows, horizon);

  // the road, wide at the dashboard and a point at the horizon
  const mid = cols / 2;
  const depth = dash - horizon;
  for (let row = 0; row < depth; row += 1) {
    const near = (row + 1) / depth;
    const half = 1 + near * cols * 0.62;
    px(mid - half, horizon + row, half * 2, 1, '#1b0f2e');
    const edge = Math.max(1, near * 3);
    px(mid - half, horizon + row, edge, 1, '#6b4fa0');
    px(mid + half - edge, horizon + row, edge, 1, '#6b4fa0');
  }
  // roadside poles come toward you
  for (let i = 0; i < 3; i += 1) {
    const z = ((i / 3 + road * 0.25) % 1) ** 2.2;
    const h = 4 + z * 46;
    const off = 3 + z * cols * 0.72;
    const foot = horizon + z * depth;
    const w = Math.max(1, z * 2.5);
    for (const side of [-1, 1]) {
      px(mid + side * off, foot - h, w, h, '#341a5c');
      px(mid + side * off - z * 4, foot - h + 2, w + z * 8, Math.max(1, z * 2), '#341a5c');
    }
  }

  // waves: cyan leaves the antenna while the agent talks, pink comes in while you do
  if (state === 'ai' || state === 'recording') {
    const ax = left + 24;
    const ay = top + 1;
    const beat = Math.floor(t * 5) % 4;
    const reach = 1 + Math.round(Math.min(1, level * 1.6) * 3);
    for (let ring = 0; ring < 4; ring += 1) {
      const lit = ring < reach && (state === 'ai' ? ring !== (beat + 3) % 4 : ring !== 3 - beat);
      if (!lit) continue;
      const r = 5 + ring * 4;
      for (let dy = -r; dy <= r; dy += 1) {
        if (Math.abs(dy) > Math.min(r * 0.68, 6)) continue;
        const dx = Math.round(Math.sqrt(r * r - dy * dy));
        px(ax + dx, ay + dy, 1, 1, color);
        px(ax - dx, ay + dy, 1, 1, color);
      }
    }
  }

  const bob = live && state !== 'thinking' ? Math.floor(t * 4) % 2 : 0;
  drawClawkie(ctx, left, top, {
    antenna: trouble ? color : live ? color : SPRITE_COLORS.c,
    look: trouble ? [0, 1] : pupils(state, t),
    sad: trouble,
    blink: state === 'idle' && t % 5 > 4.8,
    lift: bob,
  });

  const sounding = state === 'ai' || (state === 'thinking' && !muted);
  drawSpeaker(ctx, left + SPEAKER.x, top + SPEAKER.y, {
    color: sounding ? color : null,
    level: state === 'ai' ? level : 0.3,
    t,
    mark: trouble ? color : undefined,
  });

  // the dashboard covers his tail
  px(0, dash, cols, rows - dash, '#1a0d2e');
  px(0, dash, cols, 1, live || trouble ? color : '#6b4fa0');
  px(0, dash + 1, cols, 1, '#08040f');
}

function mix(a: string, b: string, amount: number): string {
  const n = (s: string, i: number) => parseInt(s.slice(i, i + 2), 16);
  return `rgb(${[1, 3, 5].map((i) => Math.round(n(a, i) * (1 - amount) + n(b, i) * amount)).join(',')})`;
}

export function NightDriveScene({ layout, state, color, intensities, muted, trouble = false }: {
  layout: SceneLayout;
  state: SceneState;
  color: string;
  intensities: number[];
  muted: boolean;
  trouble?: boolean;
}) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const level = intensities.length ? intensities.reduce((a, b) => a + b, 0) / intensities.length : 0;
  const frameRef = useRef<(() => void) | null>(null);
  const input = useRef<SceneInput>({ state, color, level, muted, trouble });
  input.current = { state, color, level, muted, trouble };

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas || typeof CanvasRenderingContext2D === 'undefined') return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    const still = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    const started = performance.now();
    let road = 0;
    let last = started;
    const frame = () => {
      const now = performance.now();
      if (!still && input.current.state !== 'idle') road += (now - last) / 1000;
      last = now;
      draw(ctx, layout, input.current, still ? 0 : (now - started) / 1000, road);
    };
    frameRef.current = frame;
    frame();
    // 10 frames a second suits the pixels and is easy on the battery.
    const timer = window.setInterval(frame, 100);
    return () => window.clearInterval(timer);
  }, [layout]);

  useLayoutEffect(() => frameRef.current?.(), [state]);

  return (
    <canvas
      ref={canvasRef}
      width={layout.cols}
      height={layout.rows}
      aria-hidden="true"
      style={{
        position: 'absolute', left: 0, top: 0, width: layout.cols * layout.cell, height: layout.rows * layout.cell,
        imageRendering: 'pixelated', pointerEvents: 'none',
      }}
    />
  );
}

/** One of the pictures above, for use on a key. */
export function PixelGlyph({ name, size }: { name: keyof typeof GLYPHS; size: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 7 7" shapeRendering="crispEdges" aria-hidden="true">
      {GLYPHS[name].flatMap((row, y) => [...row].map((c, x) => (c === '#' ? <path key={`${x}-${y}`} fill="currentColor" d={`M${x} ${y}h1v1h-1z`} /> : null)))}
    </svg>
  );
}
