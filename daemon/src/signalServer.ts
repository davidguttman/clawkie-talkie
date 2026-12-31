// The hosted signaling servers the daemon talks to. Not user
// configurable — runtime always uses this default. Internal callers may
// still pass a different value when wiring tests/internal harnesses.
//
// BounceByte is the primary. The rambly broker stays only so phones running an
// older app can still reach this daemon; see signal.ts for the list syntax.
export const DEFAULT_SIGNAL_SERVER = 'relay+https://bouncebyte.dev,https://api.rambly.app';
