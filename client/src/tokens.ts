// The night drive: near-black violet so it never glares in a dark car. Color means state:
// pink = you are recording, yellow = thinking, cyan = the agent is talking. Nothing else uses them at full size.

export type AccentKey = 'amber' | 'red' | 'cyan' | 'green' | 'magenta';

export interface Accent {
  hue: number;
  rec: string;
  recGlow: string;
}

export const HIFI = {
  bg: '#08040f',
  surface: '#1a0d2e',
  surface2: '#2a1650',
  stroke: '#3c2a5e',
  strokeStrong: '#6b4fa0',
  ink: '#ffffff',
  ink2: '#d4c9e3',
  ink3: '#a593c4',
  ink4: '#7d6ba3',

  accents: {
    amber: { hue: 36, rec: '#ff9e3b', recGlow: 'rgba(255,158,59,0.45)' },
    red: { hue: 8, rec: '#ff5a4a', recGlow: 'rgba(255,90,74,0.45)' },
    cyan: { hue: 190, rec: '#5ffbf1', recGlow: 'rgba(95,251,241,0.45)' },
    green: { hue: 150, rec: '#4ed29a', recGlow: 'rgba(78,210,154,0.45)' },
    magenta: { hue: 320, rec: '#ff6ec7', recGlow: 'rgba(255,110,199,0.45)' },
  } as Record<AccentKey, Accent>,

  ai: '#5ffbf1',
  aiGlow: 'rgba(95,251,241,0.4)',
  think: '#f9f871',
  thinkGlow: 'rgba(249,248,113,0.4)',

  fonts: {
    mono: "'IBM Plex Mono', 'JetBrains Mono', ui-monospace, monospace",
    sans: "'IBM Plex Mono', ui-monospace, monospace",
    display: "'IBM Plex Mono', ui-monospace, monospace",
  },
};
