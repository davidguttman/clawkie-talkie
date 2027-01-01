import { useEffect, useRef, useState, type Dispatch, type ReactNode, type SetStateAction } from 'react';
import { PeekScreen, PixelKey } from '../components/PeekScreen';
import { DEFAULT_MUSIC_SETTINGS, type MusicSettings, type MusicVolumeLevel, type Settings } from '../storage';
import { HoldMusicController, setHoldMusicSettings, subscribeHoldMusicMuted } from '../voice/holdMusic';
import { getHoldMusicTrackOptions, type HoldMusicTrackOption } from '../voice/holdMusicCatalog';
import type { SttCatalog, SttSelection, TtsCatalog, TtsSelection } from '../voice/protocol';

// TTS provider credentials are NOT stored on the phone — OpenClaw owns
// provider auth. This screen only edits on-device voice / export preferences.

export const DEFAULT_PROVIDER_OPTION_ID = '__default__';
const STALE_PROVIDER_OPTION_ID = '__saved_provider__';

export interface TtsVoiceOption {
  id: string;
  label: string;
  disabled?: boolean;
}

export interface TtsProviderOption {
  id: string;
  label: string;
  configured: boolean;
  selected: boolean;
  available: boolean;
  selectable: boolean;
  models: string[];
  voices: TtsVoiceOption[];
}

export interface SttProviderOption {
  id: string;
  label: string;
  configured: boolean;
  selected: boolean;
  available: boolean;
  selectable: boolean;
  models: string[];
}

export function SettingsScreen({
  onBack,
  settings,
  setSettings,
  hostPeerId,
  ttsCatalog,
  onRefreshTtsCatalog,
  sttCatalog,
  onRefreshSttCatalog,
}: {
  onBack: () => void;
  settings: Settings;
  setSettings: Dispatch<SetStateAction<Settings>>;
  hostPeerId?: string | null;
  ttsCatalog: TtsCatalog | null;
  onRefreshTtsCatalog?: () => void;
  sttCatalog: SttCatalog | null;
  onRefreshSttCatalog?: () => void;
}) {
  useEffect(() => {
    if (!ttsCatalog) onRefreshTtsCatalog?.();
  }, [ttsCatalog, onRefreshTtsCatalog]);
  useEffect(() => {
    if (!sttCatalog) onRefreshSttCatalog?.();
  }, [sttCatalog, onRefreshSttCatalog]);

  const update = <K extends keyof Settings>(k: K, v: Settings[K]) =>
    setSettings((current) => ({ ...current, [k]: v }));
  const updateTtsSelection = (selection: TtsSelection) =>
    setSettings(withTtsSelection(settings, selection));
  const updateSttSelection = (selection: SttSelection) =>
    setSettings(withSttSelection(settings, selection));
  const musicSettings = normalizeScreenMusicSettings(settings.music);
  const musicTracks = getHoldMusicTrackOptions();
  const disabledMusicTrackIds = new Set(musicSettings.disabledTracks);
  const enabledMusicTrackCount = musicTracks.filter((track) => !disabledMusicTrackIds.has(track.id)).length;
  const [musicPreviewPlaying, setMusicPreviewPlaying] = useState(false);
  const musicPreviewControllerRef = useRef<HoldMusicController | null>(null);
  const updateMusicSettings = (music: MusicSettings) => {
    const normalized = normalizeScreenMusicSettings(music);
    setHoldMusicSettings(normalized);
    setSettings((current) => withMusicSettings(current, normalized));
  };
  const stopMusicPreview = () => {
    musicPreviewControllerRef.current?.stop();
    musicPreviewControllerRef.current = null;
    setMusicPreviewPlaying(false);
  };
  const toggleMusicPreview = () => {
    if (musicPreviewPlaying) {
      stopMusicPreview();
      return;
    }
    if (enabledMusicTrackCount === 0) return;
    const controller = new HoldMusicController();
    musicPreviewControllerRef.current = controller;
    controller.start();
    setMusicPreviewPlaying(true);
  };

  useEffect(() => subscribeHoldMusicMuted((muted) => {
    setSettings((current) => {
      const music = normalizeScreenMusicSettings(current.music);
      if (music.muted === muted) return current;
      return withMusicSettings(current, { ...music, muted });
    });
  }), [setSettings]);
  useEffect(() => () => {
    musicPreviewControllerRef.current?.stop();
    musicPreviewControllerRef.current = null;
  }, []);
  useEffect(() => {
    if (musicPreviewPlaying && enabledMusicTrackCount === 0) stopMusicPreview();
  }, [enabledMusicTrackCount, musicPreviewPlaying]);

  const providerOptions = configuredTtsProviders(ttsCatalog);
  const currentProvider = providerForSelection(providerOptions, settings.tts);
  const ttsProviderValue = ttsProviderValueForSelection(providerOptions, settings.tts);
  const effectiveSelection: TtsSelection = currentProvider
    ? {
        providerId: currentProvider.id,
        model: preferredModel(currentProvider, settings.tts),
        voice: preferredVoice(currentProvider, settings.tts),
      }
    : settings.tts;
  const voiceOptions = voicesForSelection(ttsCatalog, effectiveSelection);
  const selectedVoice = voiceOptions.some((voice) => voice.id === effectiveSelection.voice)
    ? effectiveSelection.voice ?? ''
    : voiceOptions[0]?.id ?? '';
  const statusText = ttsCatalogStatusText(
    ttsCatalog,
    currentProvider,
    isDefaultTtsSelection(settings.tts),
  );

  const sttProviderOptions = configuredSttProviders(sttCatalog);
  const currentSttProvider = sttProviderForSelection(sttProviderOptions, settings.stt);
  const sttProviderValue = sttProviderValueForSelection(sttProviderOptions, settings.stt);
  const effectiveSttSelection: SttSelection = currentSttProvider
    ? {
        providerId: currentSttProvider.id,
        ...(preferredSttModel(currentSttProvider, settings.stt)
          ? { model: preferredSttModel(currentSttProvider, settings.stt) }
          : {}),
      }
    : settings.stt;
  const sttStatusText = sttCatalogStatusText(
    sttCatalog,
    currentSttProvider,
    isDefaultSttSelection(settings.stt),
  );
  return (
    <PeekScreen title="Settings" onBack={onBack}>
        <SettingsSection title="Transcription">
          <SelectRow
            label="Provider"
            value={sttProviderValue}
            setValue={(providerId) => {
              if (providerId === DEFAULT_PROVIDER_OPTION_ID) {
                updateSttSelection({});
                return;
              }
              const provider = sttProviderOptions.find((option) => option.id === providerId);
              if (!provider?.selectable) return;
              updateSttSelection(nextSttSelectionAfterProviderChange(provider, settings.stt));
            }}
            options={[
              { id: DEFAULT_PROVIDER_OPTION_ID, label: 'Default' },
              ...staleProviderOption(settings.stt, currentSttProvider, sttProviderOptions),
              ...(sttProviderOptions.length > 0
                ? sttProviderOptions.map((provider) => ({
                    id: provider.id,
                    label: provider.label,
                    disabled: !provider.selectable,
                  }))
                : [{ id: '', label: 'Loading from daemon...', disabled: true }]),
            ]}
          />
          {currentSttProvider && currentSttProvider.models.length > 1 && (
            <SelectRow
              label="Model"
              value={effectiveSttSelection.model ?? currentSttProvider.models[0] ?? ''}
              setValue={(model) => {
                if (!currentSttProvider.selectable) return;
                updateSttSelection(nextSttSelectionAfterModelChange(effectiveSttSelection, model));
              }}
              options={currentSttProvider.models.map((model) => ({ id: model, label: model }))}
              disabled={!currentSttProvider.selectable}
            />
          )}
          <StatusRow text={sttStatusText} onRefresh={onRefreshSttCatalog} />
        </SettingsSection>

        <SettingsSection title="Voice">
          <SelectRow
            label="Provider"
            value={ttsProviderValue}
            setValue={(providerId) => {
              if (providerId === DEFAULT_PROVIDER_OPTION_ID) {
                updateTtsSelection({});
                return;
              }
              const provider = providerOptions.find((option) => option.id === providerId);
              if (!provider?.selectable) return;
              updateTtsSelection(nextTtsSelectionAfterProviderChange(provider, settings.tts));
            }}
            options={[
              { id: DEFAULT_PROVIDER_OPTION_ID, label: 'Default' },
              ...staleProviderOption(settings.tts, currentProvider, providerOptions),
              ...(providerOptions.length > 0
                ? providerOptions.map((provider) => ({
                    id: provider.id,
                    label: providerSelectLabel(provider),
                    disabled: !provider.selectable,
                  }))
                : [{ id: '', label: 'Loading from daemon...', disabled: true }]),
            ]}
          />
          {currentProvider && currentProvider.models.length > 1 && (
            <SelectRow
              label="Model"
              value={effectiveSelection.model ?? currentProvider.models[0] ?? ''}
              setValue={(model) => {
                if (!currentProvider.selectable) return;
                updateTtsSelection({
                  providerId: currentProvider.id,
                  model,
                  voice: preferredVoice(currentProvider, settings.tts),
                });
              }}
              options={currentProvider.models.map((model) => ({ id: model, label: model }))}
              disabled={!currentProvider.selectable}
            />
          )}
          {currentProvider ? (
            <SelectRow
              label="Voice"
              value={selectedVoice}
              setValue={(voiceId) => {
                if (!currentProvider?.selectable) return;
                const voice = voiceOptions.find((option) => option.id === voiceId);
                if (!voice || voice.disabled) return;
                updateTtsSelection(nextTtsSelectionAfterVoiceChange(effectiveSelection, voice));
              }}
              options={voiceOptions.length > 0
                ? voiceOptions
                : [{ id: '', label: 'No voices available', disabled: true }]}
              disabled={!currentProvider?.selectable || voiceOptions.every((voice) => voice.disabled)}
            />
          ) : (
            <SelectRow
              label="Voice"
              value=""
              setValue={() => undefined}
              options={[{
                id: '',
                label: isDefaultTtsSelection(settings.tts)
                  ? 'Select a provider to choose a voice'
                  : 'Saved provider unavailable',
                disabled: true,
              }]}
              disabled
            />
          )}
          <StatusRow text={statusText} onRefresh={onRefreshTtsCatalog} />
        </SettingsSection>

        <SettingsSection title="Export">
          <SegmentedRow
            label="Format"
            value={settings.format}
            setValue={(v) => update('format', v)}
            options={[
              { id: 'md', label: 'Markdown' },
              { id: 'txt', label: 'Text' },
              { id: 'json', label: 'JSON' },
            ]}
          />
          <ToggleRow
            label="Include timestamps"
            value={settings.timestamps}
            setValue={(v) => update('timestamps', v)}
          />
        </SettingsSection>

        <SettingsSection title="Hold music">
          <ToggleRow
            label="Play while thinking"
            value={!musicSettings.muted}
            setValue={(enabled) => updateMusicSettings({ ...musicSettings, muted: !enabled })}
          />
          <ToggleRow
            label="Audio effects"
            sub="Hiss and crackle, like a real phone on hold"
            value={musicSettings.effects}
            setValue={(effects) => updateMusicSettings({ ...musicSettings, effects })}
          />
          <SegmentedRow<MusicVolumeLevel>
            label="Volume"
            value={musicSettings.volumeLevel}
            setValue={(volumeLevel) => updateMusicSettings({ ...musicSettings, volumeLevel })}
            options={[
              { id: 'low', label: 'Low' },
              { id: 'medium', label: 'Medium' },
              { id: 'high', label: 'High' },
            ]}
          />
          <ButtonRow
            label="Preview"
            buttonLabel={musicPreviewPlaying ? 'Stop' : 'Start'}
            onClick={toggleMusicPreview}
            disabled={enabledMusicTrackCount === 0}
          />
          {musicTracks.length > 0 ? (
            <SongsSubCategory
              tracks={musicTracks}
              disabledTrackIds={musicSettings.disabledTracks}
              onToggle={(trackId, enabled) => updateMusicSettings(
                musicSettingsWithTrackEnabled(musicSettings, trackId, enabled),
              )}
            />
          ) : (
            <StatusRow text="No hold music tracks available" />
          )}
        </SettingsSection>

        <SettingsSection title="Technical">
          <TechnicalRow label="Host ID" value={formatSettingsHostId(hostPeerId)} />
        </SettingsSection>
    </PeekScreen>
  );
}

function formatSettingsHostId(hostPeerId?: string | null): string {
  return hostPeerId?.trim() || 'Unavailable';
}

export function configuredTtsProviders(catalog: TtsCatalog | null): TtsProviderOption[] {
  if (!catalog) return [];
  return catalog.providers
    .map((provider) => ({
      id: provider.id,
      label: provider.name || provider.id,
      configured: provider.configured,
      selected: provider.selected || provider.id === catalog.activeProvider,
      available: provider.available,
      selectable:
        provider.configured
        && provider.available
        && (provider.models.length > 0 || provider.voices.length > 0),
      models: [...provider.models],
      voices: provider.voices.map((voice) => ({ id: voice.id, label: voice.name || voice.id })),
    }))
    .sort((a, b) => providerRank(a) - providerRank(b)
      || Number(b.selected) - Number(a.selected)
      || a.label.localeCompare(b.label));
}

export function voicesForSelection(
  catalog: TtsCatalog | null,
  selection: TtsSelection,
): TtsVoiceOption[] {
  if (!catalog) {
    return selection.voice ? [{ id: selection.voice, label: selection.voice, disabled: true }] : [];
  }

  const providers = configuredTtsProviders(catalog);
  const provider = providerForSelection(providers, selection);
  if (!provider) {
    return selection.voice ? [{ id: selection.voice, label: selection.voice, disabled: true }] : [];
  }

  return provider.voices.map((voice) => ({
    ...voice,
    disabled: !provider.selectable || voice.disabled,
  }));
}

export function nextTtsSelectionAfterProviderChange(
  provider: TtsProviderOption,
  current: TtsSelection = {},
): TtsSelection {
  if (!provider.selectable) return { ...current };
  return {
    providerId: provider.id,
    ...(preferredModel(provider, current) ? { model: preferredModel(provider, current) } : {}),
    ...(preferredVoice(provider, current) ? { voice: preferredVoice(provider, current) } : {}),
  };
}

export function nextTtsSelectionAfterVoiceChange(
  selection: TtsSelection,
  voice: TtsVoiceOption,
): TtsSelection {
  return {
    ...selection,
    voice: voice.id,
  };
}

export function withLegacyVoiceSelection(settings: Settings, voice: string): Settings {
  return withTtsSelection(settings, { ...settings.tts, voice });
}

export function withTtsSelection(settings: Settings, selection: TtsSelection): Settings {
  return {
    ...settings,
    voice: selection.voice ?? '',
    tts: selection,
  };
}

export function withSttSelection(settings: Settings, selection: SttSelection): Settings {
  return { ...settings, stt: selection };
}

export function withMusicSettings(settings: Settings, music: MusicSettings): Settings {
  return { ...settings, music: normalizeScreenMusicSettings(music) };
}

export function withMusicMuted(settings: Settings, muted: boolean): Settings {
  return withMusicSettings(settings, { ...normalizeScreenMusicSettings(settings.music), muted });
}

export function withMusicEffects(settings: Settings, effects: boolean): Settings {
  return withMusicSettings(settings, { ...normalizeScreenMusicSettings(settings.music), effects });
}

export function withMusicVolumeLevel(settings: Settings, volumeLevel: MusicVolumeLevel): Settings {
  return withMusicSettings(settings, { ...normalizeScreenMusicSettings(settings.music), volumeLevel });
}

export function withMusicTrackEnabled(
  settings: Settings,
  track: string,
  enabled: boolean,
): Settings {
  return withMusicSettings(
    settings,
    musicSettingsWithTrackEnabled(normalizeScreenMusicSettings(settings.music), track, enabled),
  );
}

export function musicSettingsWithTrackEnabled(
  music: MusicSettings,
  track: string,
  enabled: boolean,
): MusicSettings {
  const normalized = normalizeScreenMusicSettings(music);
  const disabledTracks = enabled
    ? normalized.disabledTracks.filter((item) => item !== track)
    : [...normalized.disabledTracks.filter((item) => item !== track), track];
  return { ...normalized, disabledTracks };
}

function normalizeScreenMusicSettings(value: Partial<MusicSettings> | undefined): MusicSettings {
  const legacyVolume = (value as { volume?: unknown } | undefined)?.volume;
  return {
    muted: isSilentLegacyScreenMusicVolume(legacyVolume)
      ? true
      : typeof value?.muted === 'boolean'
        ? value.muted
        : DEFAULT_MUSIC_SETTINGS.muted,
    effects: typeof value?.effects === 'boolean' ? value.effects : DEFAULT_MUSIC_SETTINGS.effects,
    volumeLevel: normalizeScreenMusicVolumeLevel(value?.volumeLevel, legacyVolume),
    disabledTracks: Array.isArray(value?.disabledTracks) ? [...value.disabledTracks] : [],
  };
}

function normalizeScreenMusicVolumeLevel(value: unknown, legacyVolume: unknown): MusicVolumeLevel {
  if (isSilentLegacyScreenMusicVolume(legacyVolume)) return 'low';
  if (value === 'low' || value === 'medium' || value === 'high') return value;
  if (typeof legacyVolume === 'number' && Number.isFinite(legacyVolume)) {
    const clamped = Math.min(1, Math.max(0, legacyVolume));
    if (clamped <= 0.33) return 'low';
    if (clamped >= 0.67) return 'high';
  }
  return DEFAULT_MUSIC_SETTINGS.volumeLevel;
}

function isSilentLegacyScreenMusicVolume(value: unknown): boolean {
  return typeof value === 'number' && Number.isFinite(value) && value <= 0;
}

export function isDefaultTtsSelection(selection: TtsSelection): boolean {
  return !selection.providerId && !selection.model && !selection.voice;
}

export function isDefaultSttSelection(selection: SttSelection): boolean {
  return !selection.providerId && !selection.model;
}

export function ttsProviderValueForSelection(
  providers: TtsProviderOption[],
  selection: TtsSelection,
): string {
  return providerForSelection(providers, selection)?.id
    ?? selection.providerId
    ?? (isDefaultTtsSelection(selection) ? undefined : STALE_PROVIDER_OPTION_ID)
    ?? DEFAULT_PROVIDER_OPTION_ID;
}

export function sttProviderValueForSelection(
  providers: SttProviderOption[],
  selection: SttSelection,
): string {
  return sttProviderForSelection(providers, selection)?.id
    ?? selection.providerId
    ?? (isDefaultSttSelection(selection) ? undefined : STALE_PROVIDER_OPTION_ID)
    ?? DEFAULT_PROVIDER_OPTION_ID;
}

export function configuredSttProviders(catalog: SttCatalog | null): SttProviderOption[] {
  if (!catalog) return [];
  return catalog.providers
    .map((provider) => {
      const selectable = provider.configured && provider.available && provider.models.length > 0;
      const baseLabel = provider.name || provider.id;
      const label = provider.configured && provider.available && provider.models.length === 0
        ? `${baseLabel} (no model)`
        : baseLabel;
      return {
        id: provider.id,
        label,
        configured: provider.configured,
        selected: provider.selected || provider.id === catalog.activeProvider,
        available: provider.available,
        selectable,
        models: [...provider.models],
      };
    })
    .sort((a, b) => providerRank(a) - providerRank(b)
      || Number(b.selected) - Number(a.selected)
      || a.label.localeCompare(b.label));
}

export function nextSttSelectionAfterProviderChange(
  provider: SttProviderOption,
  current: SttSelection = {},
): SttSelection {
  if (!provider.selectable) return { ...current };
  const model = preferredSttModel(provider, current);
  return {
    providerId: provider.id,
    ...(model ? { model } : {}),
  };
}

export function nextSttSelectionAfterModelChange(
  selection: SttSelection,
  model: string,
): SttSelection {
  return {
    ...selection,
    model,
  };
}

export function ttsCatalogStatusText(
  catalog: TtsCatalog | null,
  provider: TtsProviderOption | undefined,
  isDefaultSelection = false,
): string {
  if (!catalog) {
    return isDefaultSelection ? 'Loading voice providers from daemon' : 'Connect to daemon to load voices';
  }
  if (isDefaultSelection) {
    return catalog.providers.length === 0
      ? 'No voice providers loaded'
      : 'OpenClaw will choose voice defaults';
  }
  if (!provider?.selectable) return 'Provider unavailable';
  return 'Loaded from daemon';
}

export function sttCatalogStatusText(
  catalog: SttCatalog | null,
  provider: SttProviderOption | undefined,
  isDefaultSelection = false,
): string {
  if (!catalog) {
    return isDefaultSelection
      ? 'Loading transcription providers from daemon'
      : 'Connect to daemon to load transcription providers';
  }
  if (isDefaultSelection) {
    return catalog.providers.length === 0
      ? 'No transcription providers loaded'
      : 'OpenClaw will choose transcription defaults';
  }
  if (provider && provider.models.length === 0) return 'Transcription provider has no selectable models';
  if (!provider?.selectable) return 'Transcription provider unavailable';
  return 'Loaded from daemon';
}

function sttProviderForSelection(
  providers: SttProviderOption[],
  selection: SttSelection,
): SttProviderOption | undefined {
  if (!selection.providerId) return undefined;
  return providers.find((provider) => provider.id === selection.providerId);
}

function preferredSttModel(provider: SttProviderOption, selection: SttSelection): string | undefined {
  if (selection.model && provider.models.includes(selection.model)) return selection.model;
  return provider.models[0];
}

export function providerSelectLabel(provider: TtsProviderOption): string {
  if (
    provider.configured
    && provider.available
    && provider.models.length === 0
    && provider.voices.length === 0
  ) {
    return `${provider.label} (no voices)`;
  }
  return provider.label;
}

function providerRank(
  provider: Pick<TtsProviderOption, 'selectable' | 'configured' | 'available'>,
): number {
  if (provider.selectable) return 0;
  if (provider.configured && provider.available) return 1;
  if (provider.configured) return 2;
  if (provider.available) return 3;
  return 4;
}

function providerForSelection(
  providers: TtsProviderOption[],
  selection: TtsSelection,
): TtsProviderOption | undefined {
  if (!selection.providerId) return undefined;
  return providers.find((provider) => provider.id === selection.providerId);
}

function preferredModel(provider: TtsProviderOption, selection: TtsSelection): string | undefined {
  if (selection.model && provider.models.includes(selection.model)) return selection.model;
  return provider.models[0];
}

function preferredVoice(provider: TtsProviderOption, selection: TtsSelection): string | undefined {
  if (selection.voice && provider.voices.some((voice) => voice.id === selection.voice)) {
    return selection.voice;
  }
  return provider.voices[0]?.id;
}

function staleProviderOption<T extends { id: string }>(
  selection: { providerId?: string; model?: string; voice?: string },
  currentProvider: T | undefined,
  providerOptions: T[],
): Array<{ id: string; label: string; disabled: true }> {
  const providerId = selection.providerId;
  if (!providerId || currentProvider || providerOptions.some((provider) => provider.id === providerId)) {
    if (!providerId && (selection.model || selection.voice)) {
      return [{ id: STALE_PROVIDER_OPTION_ID, label: 'Saved selection (unavailable)', disabled: true }];
    }
    return [];
  }
  return [{ id: providerId, label: `${providerId} (unavailable)`, disabled: true }];
}

function SettingsSection({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="settings">
      <h2>{title}</h2>
      <div>{children}</div>
    </section>
  );
}

function TechnicalRow({ label, value }: { label: string; value: string }) {
  return (
    <div className="setting setting-stack">
      <span>{label}</span>
      <code>{value}</code>
    </div>
  );
}

function SettingLabel({ label, sub }: { label: string; sub?: string }) {
  return (
    <span className="setting-label">
      {label}
      {sub && <small>{sub}</small>}
    </span>
  );
}

function ToggleRow({
  label,
  sub,
  value,
  setValue,
}: {
  label: string;
  sub?: string;
  value: boolean;
  setValue: (v: boolean) => void;
}) {
  return (
    <div className="setting">
      <SettingLabel label={label} sub={sub} />
      <button type="button" role="switch" className="switch" aria-checked={value} aria-label={label} onClick={() => setValue(!value)}>
        <span aria-hidden="true" />
      </button>
    </div>
  );
}

function ButtonRow({
  label,
  buttonLabel,
  onClick,
  disabled = false,
}: {
  label: string;
  buttonLabel: string;
  onClick: () => void;
  disabled?: boolean;
}) {
  return (
    <div className="setting">
      <SettingLabel label={label} />
      <PixelKey onClick={onClick} disabled={disabled}>{buttonLabel}</PixelKey>
    </div>
  );
}

function SelectRow<T extends string>({
  label,
  value,
  setValue,
  options,
  disabled = false,
}: {
  label: string;
  value: T;
  setValue: (v: T) => void;
  options: { id: T; label: string; disabled?: boolean }[];
  disabled?: boolean;
}) {
  return (
    <label className="setting setting-stack">
      <span>{label}</span>
      <select value={value} disabled={disabled} onChange={(e) => setValue(e.target.value as T)}>
        {options.map((option) => (
          <option key={option.id || option.label} value={option.id} disabled={option.disabled}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  );
}

function StatusRow({ text, onRefresh }: { text: string; onRefresh?: () => void }) {
  return (
    <div className="setting setting-status">
      <span>{text}</span>
      {onRefresh && (
        <button type="button" className="quiet-link" onClick={onRefresh}>
          Refresh
        </button>
      )}
    </div>
  );
}

function SongsSubCategory({
  tracks,
  disabledTrackIds,
  onToggle,
}: {
  tracks: HoldMusicTrackOption[];
  disabledTrackIds: string[];
  onToggle: (trackId: string, enabled: boolean) => void;
}) {
  const [open, setOpen] = useState(false);
  const enabled = tracks.filter((track) => !disabledTrackIds.includes(track.id)).length;

  return (
    <>
      <button type="button" className="setting setting-open" aria-expanded={open} aria-label="Songs, expand" onClick={() => setOpen((v) => !v)}>
        <SettingLabel label="Songs" />
        <span>{enabled === 0 ? 'None' : `${enabled} of ${tracks.length}`} {open ? '▲' : '▼'}</span>
      </button>
      {open &&
        tracks.map((track) => (
          <ToggleRow
            key={track.id}
            label={track.label}
            value={!disabledTrackIds.includes(track.id)}
            setValue={(next) => onToggle(track.id, next)}
          />
        ))}
    </>
  );
}

function SegmentedRow<T extends string>({
  label,
  value,
  setValue,
  options,
}: {
  label: string;
  value: T;
  setValue: (v: T) => void;
  options: { id: T; label: string }[];
}) {
  return (
    <div className="setting setting-stack">
      <span>{label}</span>
      <div className="segments">
        {options.map((option) => (
          <PixelKey key={option.id} aria-pressed={value === option.id} onClick={() => setValue(option.id)}>
            {option.label}
          </PixelKey>
        ))}
      </div>
    </div>
  );
}
