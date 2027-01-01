import { describe, expect, it } from 'vitest';
import { formatWhen } from '../client/src/screens/History';

const now = new Date(2027, 0, 1, 11, 0);

describe('history dates', () => {
  it('says Today, drops the year when recent, and keeps it when old', () => {
    expect(formatWhen(new Date(2027, 0, 1, 9, 5).toISOString(), now)).toMatch(/^Today /);
    expect(formatWhen(new Date(2026, 11, 31, 8, 35).toISOString(), now)).not.toMatch(/2026|Today/);
    expect(formatWhen(new Date(2025, 0, 2, 8, 35).toISOString(), now)).toMatch(/2025/);
    expect(formatWhen('nonsense', now)).toBe('nonsense');
  });
});
