import { useEffect, useState } from 'react';
import { PeekScreen } from '../components/PeekScreen';
import { listTranscriptSessions, type TranscriptSessionMeta } from '../storage';

export function HistoryScreen({
  onBack,
  onOpenSession,
}: {
  onBack: () => void;
  onOpenSession: (sessionId: string) => void;
}) {
  const [sessions, setSessions] = useState<TranscriptSessionMeta[]>(() =>
    listTranscriptSessions(),
  );

  useEffect(() => {
    const refresh = () => setSessions(listTranscriptSessions());
    window.addEventListener('storage', refresh);
    refresh();
    return () => window.removeEventListener('storage', refresh);
  }, []);

  return (
    <PeekScreen title="History" status="On this device" onBack={onBack}>
      {sessions.length === 0 ? (
        <div className="peek-empty">Conversations show up here after Clawkie finishes a reply.</div>
      ) : (
        <div className="peek-rows">
          {sessions.map((session) => (
            <button key={session.id} type="button" className="peek-row" onClick={() => onOpenSession(session.id)}>
              <span className="peek-row-title peek-row-title-long">{session.preview.replace(/^(AI|You): /, '')}</span>
              <span className="peek-row-meta">
                <span>{formatWhen(session.updatedAt)}</span>
                <span>{session.turnCount === 1 ? '1 message' : `${session.turnCount} messages`}</span>
              </span>
            </button>
          ))}
        </div>
      )}
    </PeekScreen>
  );
}

export function formatWhen(value: string, now = new Date()): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  const time = date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  if (date.toDateString() === now.toDateString()) return `Today ${time}`;
  // The year only helps once the month could be mistaken for a recent one.
  const recent = now.getTime() - date.getTime() < 300 * 24 * 60 * 60 * 1000;
  return `${date.toLocaleDateString([], { month: 'short', day: 'numeric', ...(recent ? {} : { year: 'numeric' }) })}, ${time}`;
}
