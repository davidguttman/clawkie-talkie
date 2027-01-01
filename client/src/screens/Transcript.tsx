import { useEffect, useState } from 'react';
import { PeekScreen, PixelKey } from '../components/PeekScreen';
import { formatWhen } from './History';
import {
  exportTranscript,
  loadTranscriptSession,
  type Settings,
  type TranscriptSession,
  type TranscriptTurn,
} from '../storage';

export function TranscriptScreen({
  sessionId,
  onBack,
  settings,
}: {
  sessionId?: string;
  onBack: () => void;
  settings: Settings;
}) {
  const [session, setSession] = useState<TranscriptSession | null>(() =>
    sessionId ? loadTranscriptSession(sessionId) : null,
  );
  const canExport = !!session && session.turns.length > 0;

  useEffect(() => {
    setSession(sessionId ? loadTranscriptSession(sessionId) : null);
  }, [sessionId]);

  return (
    <PeekScreen
      title="Transcript"
      status={session ? formatWhen(session.updatedAt) : undefined}
      onBack={onBack}
      keys={canExport && <PixelKey go onClick={() => session && downloadTranscript(session, settings)}>Export</PixelKey>}
    >
      {!session || session.turns.length === 0 ? (
        <div className="peek-empty">This device has not saved any messages for this session yet.</div>
      ) : (
        session.turns.map((turn) => <TurnBubble key={turn.id} turn={turn} showTimestamp={settings.timestamps} />)
      )}
    </PeekScreen>
  );
}

function TurnBubble({ turn, showTimestamp }: { turn: TranscriptTurn; showTimestamp: boolean }) {
  return (
    <article className={turn.role === 'assistant' ? 'turn turn-agent' : 'turn'}>
      <h2>
        {turn.role === 'assistant' ? 'Agent' : 'You'}
        {showTimestamp && <small>{formatWhen(turn.createdAt)}</small>}
        {turn.error && <small className="turn-error">{turn.error}</small>}
      </h2>
      <p>{turn.text || '(no text)'}</p>
    </article>
  );
}

function downloadTranscript(session: TranscriptSession, settings: Settings): void {
  const exported = exportTranscript(session, settings);
  const blob = new Blob([exported.body], { type: exported.mime });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = exported.filename;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  URL.revokeObjectURL(url);
}
