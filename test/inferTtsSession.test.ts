import { describe, expect, it, vi } from 'vitest';
import { OpenClawInferTtsSession, TTS_SAMPLE_RATE } from '../daemon/src/ttsSession';

function makeCallbacks() {
  const events: string[] = [];
  return {
    events,
    cb: {
      onOpen: vi.fn(() => events.push('open')),
      onAudio: vi.fn((pcm: Uint8Array) => events.push(`audio:${Buffer.from(pcm).toString('hex')}`)),
      onDone: vi.fn(() => events.push('done')),
      onError: vi.fn((message: string) => events.push(`error:${message}`)),
    },
  };
}

describe('OpenClawInferTtsSession', () => {
  it('decodes the path returned by a fallback provider instead of the requested MP3', async () => {
    const { cb, events } = makeCallbacks();
    const audioPath = '/tmp/clawkie-tts-test/reply.wav';
    const convertAudioToPcm = vi.fn(async () => Buffer.from([1, 2]));
    new OpenClawInferTtsSession(
      {
        text: 'spoken reply',
        createTempDir: async () => '/tmp/clawkie-tts-test',
        cleanupTempDir: async () => undefined,
        exec: async () => ({
          stdout: JSON.stringify({ ok: true, outputs: [{ path: audioPath }] }),
          stderr: '',
        }),
        convertAudioToPcm,
      },
      cb,
    );
    await vi.waitFor(() => expect(cb.onDone).toHaveBeenCalledOnce());
    expect(convertAudioToPcm).toHaveBeenCalledWith(expect.objectContaining({ audioPath }));
    expect(events).toEqual(['open', 'audio:0102', 'done']);
  });

  it('synthesizes with OpenClaw infer, converts MP3 to PCM, and emits audio lifecycle callbacks', async () => {
    const { cb, events } = makeCallbacks();
    const synthesize = vi.fn(async () => '/tmp/clawkie-tts-test/reply.mp3');
    const convertAudioToPcm = vi.fn(async () => Buffer.from([1, 2, 3, 4]));
    const cleanupTempDir = vi.fn(async () => undefined);

    new OpenClawInferTtsSession(
      {
        text: 'spoken reply',
        voice: 'rex',
        model: 'openai/gpt-4o-mini-tts',
        synthesize,
        convertAudioToPcm,
        createTempDir: async () => '/tmp/clawkie-tts-test',
        cleanupTempDir,
      },
      cb,
    );

    await vi.waitFor(() => expect(cb.onDone).toHaveBeenCalledTimes(1));

    expect(synthesize).toHaveBeenCalledWith(
      expect.objectContaining({
        text: 'spoken reply',
        outputPath: '/tmp/clawkie-tts-test/reply.mp3',
        voice: 'rex',
        model: 'openai/gpt-4o-mini-tts',
      }),
    );
    expect(convertAudioToPcm).toHaveBeenCalledWith(
      expect.objectContaining({
        audioPath: '/tmp/clawkie-tts-test/reply.mp3',
        sampleRate: TTS_SAMPLE_RATE,
      }),
    );
    expect(events).toEqual(['open', 'audio:01020304', 'done']);
    expect(cleanupTempDir).toHaveBeenCalledWith('/tmp/clawkie-tts-test');
  });

  it('emits sanitized OpenClaw infer TTS diagnostics and not audio callbacks when synth fails', async () => {
    const { cb, events } = makeCallbacks();
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => undefined);

    new OpenClawInferTtsSession(
      {
        text: 'spoken reply',
        synthesize: async () => {
          throw Object.assign(new Error('provider failed --text "spoken reply" token-secret'), {
            stderr: '401 missing api_key=super-secret',
          });
        },
        convertAudioToPcm: vi.fn(async () => Buffer.from([1, 2])),
        createTempDir: async () => '/tmp/clawkie-tts-test',
        cleanupTempDir: async () => undefined,
      },
      cb,
    );

    await vi.waitFor(() => expect(cb.onError).toHaveBeenCalledTimes(1));

    expect(events).toEqual([
      'error:openclaw_infer_tts_failed: provider failed --text [redacted] [redacted] 401 missing api_key=[redacted]',
    ]);
    expect(consoleError).toHaveBeenCalledWith(
      '[tts] openclaw_infer_tts_failed: provider failed --text [redacted] [redacted] 401 missing api_key=[redacted]',
    );
    consoleError.mockRestore();
    expect(cb.onOpen).not.toHaveBeenCalled();
    expect(cb.onAudio).not.toHaveBeenCalled();
    expect(cb.onDone).not.toHaveBeenCalled();
  });
});
