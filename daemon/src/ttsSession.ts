// OpenClaw infer TTS — terminated in the daemon.
//
// The daemon asks the first-party OpenClaw infer CLI to synthesize the
// reply into a temporary audio file using local transport and the per-request
// model/voice selection when provided, decodes the returned file to PCM16LE mono,
// then forwards the PCM over the existing phone TTS path. The phone wire
// format stays PCM16LE mono
// @ 24 kHz for DataChannel delivery; VoiceSession resamples to 48 kHz
// when feeding the daemon WebRTC audio track.

import { execFile } from 'node:child_process';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  synthesizeTtsWithOpenClawInfer,
  type OpenClawInferExec,
} from './openclawInfer.js';

export const TTS_SAMPLE_RATE = 24000;
const FFMPEG_MAX_BUFFER_BYTES = 64 * 1024 * 1024;
const PCM_CHUNK_BYTES = 4_800; // 100 ms of mono PCM16 at 24 kHz

export interface TtsSessionOptions {
  text: string;
  voice?: string;
  model?: string;
  sampleRate?: number;
  synthesize?: SynthesizeTtsFn;
  convertAudioToPcm?: ConvertAudioToPcmFn;
  createTempDir?: CreateTempDirFn;
  cleanupTempDir?: CleanupTempDirFn;
  exec?: OpenClawInferExec;
}

export interface TtsSessionCallbacks {
  onOpen?: () => void;
  onAudio: (pcm: Uint8Array) => void;
  onDone: () => void;
  onError: (message: string) => void;
}

type SynthesizeTtsFn = (request: {
  text: string;
  outputPath: string;
  voice?: string;
  model?: string;
  signal?: AbortSignal;
  exec?: OpenClawInferExec;
}) => Promise<string>;
type ConvertAudioToPcmFn = (request: {
  audioPath: string;
  sampleRate: number;
  signal?: AbortSignal;
}) => Promise<Buffer>;
type CreateTempDirFn = () => Promise<string>;
type CleanupTempDirFn = (path: string) => Promise<void>;

export class OpenClawInferTtsSession {
  private readonly abortController = new AbortController();
  private closed = false;
  private doneFired = false;
  private errorFired = false;
  private readonly sampleRate: number;

  constructor(
    private readonly opts: TtsSessionOptions,
    private readonly cb: TtsSessionCallbacks,
  ) {
    this.sampleRate = opts.sampleRate || TTS_SAMPLE_RATE;
    void this.run();
  }

  cancel(): void {
    if (this.closed) return;
    this.closed = true;
    this.abortController.abort();
  }

  private async run(): Promise<void> {
    let tempDir: string | undefined;
    try {
      tempDir = await this.createTempDir();
      // A fallback provider may change the requested extension (e.g. WAV).
      const audioPath = await this.synthesize({
        text: this.opts.text,
        outputPath: join(tempDir, 'reply.mp3'),
        voice: this.opts.voice,
        model: this.opts.model,
        signal: this.abortController.signal,
        exec: this.opts.exec,
      });
      if (this.closed) return;

      const pcm = await this.convertAudioToPcm({
        audioPath,
        sampleRate: this.sampleRate,
        signal: this.abortController.signal,
      });
      if (this.closed) return;

      this.cb.onOpen?.();
      for (let offset = 0; offset < pcm.byteLength && !this.closed; offset += PCM_CHUNK_BYTES) {
        this.cb.onAudio(new Uint8Array(pcm.subarray(offset, offset + PCM_CHUNK_BYTES)));
      }
      if (this.closed) return;
      this.finish();
    } catch (err) {
      if (!this.closed) {
        const message = sanitizedTtsErrorMessage(err);
        console.error(`[tts] ${message}`);
        this.fail(message);
      }
    } finally {
      if (tempDir) await this.cleanupTempDir(tempDir);
    }
  }

  private synthesize(request: {
    text: string;
    outputPath: string;
    voice?: string;
    model?: string;
    signal?: AbortSignal;
    exec?: OpenClawInferExec;
  }): Promise<string> {
    return this.opts.synthesize?.(request) ?? synthesizeTtsWithOpenClawInfer(request);
  }

  private convertAudioToPcm(request: {
    audioPath: string;
    sampleRate: number;
    signal?: AbortSignal;
  }): Promise<Buffer> {
    return this.opts.convertAudioToPcm?.(request) ?? convertAudioToPcm(request);
  }

  private createTempDir(): Promise<string> {
    return this.opts.createTempDir?.() ?? mkdtemp(join(tmpdir(), 'clawkie-openclaw-tts-'));
  }

  private async cleanupTempDir(path: string): Promise<void> {
    try {
      if (this.opts.cleanupTempDir) {
        await this.opts.cleanupTempDir(path);
      } else {
        await rm(path, { recursive: true, force: true });
      }
    } catch {
      // best effort cleanup
    }
  }

  private finish(): void {
    if (this.doneFired || this.errorFired) return;
    this.doneFired = true;
    this.closed = true;
    this.abortController.abort();
    this.cb.onDone();
  }

  private fail(message: string): void {
    if (this.doneFired || this.errorFired) return;
    this.errorFired = true;
    this.closed = true;
    this.abortController.abort();
    this.cb.onError(message);
  }
}

function sanitizeTtsErrorText(text: string): string {
  return text
    .replace(/("--text"\s+)"(?:\\.|[^"\\])*"/g, '$1"[redacted]"')
    .replace(/("-t"\s+)"(?:\\.|[^"\\])*"/g, '$1"[redacted]"')
    .replace(/(--text\s+)(?:"(?:\\.|[^"\\])*"|'[^']*'|\S+)/g, '$1[redacted]')
    .replace(/(-t\s+)(?:"(?:\\.|[^"\\])*"|'[^']*'|\S+)/g, '$1[redacted]')
    .replace(/((?:authorization|proxy-authorization)\s*:\s*(?:bearer|basic)\s+)\S+/gi, '$1[redacted]')
    .replace(/([A-Za-z0-9_.-]*(?:api[_-]?key|apikey|secret|token|credential|password)[A-Za-z0-9_.-]*\s*[=:]\s*)(?:"(?:\\.|[^"\\])*"|'[^']*'|\S+)/gi, '$1[redacted]')
    .replace(/\b(token-[A-Za-z0-9_.-]+)\b/gi, '[redacted]')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 1000);
}

function sanitizedTtsErrorMessage(err: unknown): string {
  const parts: string[] = [];
  if (err instanceof Error && err.message) parts.push(err.message);
  if (err && typeof err === 'object') {
    const maybe = err as { stderr?: unknown; stdout?: unknown };
    if (typeof maybe.stderr === 'string' && maybe.stderr.trim()) parts.push(maybe.stderr);
    if (Buffer.isBuffer(maybe.stderr) && maybe.stderr.length > 0) parts.push(maybe.stderr.toString('utf8'));
    if (typeof maybe.stdout === 'string' && maybe.stdout.trim()) parts.push(maybe.stdout);
    if (Buffer.isBuffer(maybe.stdout) && maybe.stdout.length > 0) parts.push(maybe.stdout.toString('utf8'));
  }
  const detail = sanitizeTtsErrorText(parts.join(' ') || 'unknown');
  return detail.startsWith('openclaw_infer_tts_failed')
    ? detail
    : `openclaw_infer_tts_failed: ${detail}`;
}

export function convertAudioToPcm(request: {
  audioPath: string;
  sampleRate?: number;
  signal?: AbortSignal;
}): Promise<Buffer> {
  const sampleRate = request.sampleRate ?? TTS_SAMPLE_RATE;
  return new Promise((resolve, reject) => {
    execFile(
      'ffmpeg',
      [
        '-hide_banner',
        '-loglevel',
        'error',
        '-i',
        request.audioPath,
        '-f',
        's16le',
        '-acodec',
        'pcm_s16le',
        '-ac',
        '1',
        '-ar',
        String(sampleRate),
        'pipe:1',
      ],
      {
        encoding: 'buffer',
        maxBuffer: FFMPEG_MAX_BUFFER_BYTES,
        signal: request.signal,
      },
      (error, stdout, stderr) => {
        if (error) {
          reject(Object.assign(error, { stderr }));
          return;
        }
        resolve(Buffer.isBuffer(stdout) ? stdout : Buffer.from(stdout));
      },
    );
  });
}
