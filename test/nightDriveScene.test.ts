import { describe, expect, it } from 'vitest';
import { GLYPHS } from '../client/src/components/NightDriveScene';

describe('the pictures on Clawkie\'s button', () => {
  it.each(Object.entries(GLYPHS))('%s is centered', (_name, rows) => {
    const filled = rows.flatMap((row, y) => [...row].flatMap((c, x) => (c === '#' ? [[x, y]] : [])));
    const middle = (axis: 0 | 1) => {
      const values = filled.map((cell) => cell[axis]);
      return (Math.min(...values) + Math.max(...values)) / 2;
    };
    expect(rows).toHaveLength(7);
    expect(rows.every((row) => row.length === 7)).toBe(true);
    expect([middle(0), middle(1)]).toEqual([3, 3]);
  });
});
