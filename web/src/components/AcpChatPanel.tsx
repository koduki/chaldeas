import { useEffect, useRef, useState } from 'react';
import type {
  AcpAgentPreset,
  AcpChatMessage,
  AcpSessionStatus,
  AdrDraft,
  StagedDiffProposal
} from '../types';

export interface AcpChatPanelProps {
  presets: AcpAgentPreset[];
  selectedPresetId: string;
  onSelectPreset: (presetId: string) => void;
  sessionStatus: AcpSessionStatus;
  messages: AcpChatMessage[];
  selectedElementIds: string[];
  selectedEdgeIds: string[];
  activeViewKey: string;
  diffs: StagedDiffProposal[];
  activeDiffId: string | null;
  latestAdrDraft: AdrDraft | null;
  error: string | null;
  onConnect: (presetId: string, customCommand?: string, customArgs?: string[]) => void;
  onDisconnect: () => void;
  onSendPrompt: (prompt: string) => void;
  onCancelPrompt: () => void;
  onOpenDiff: (diffId: string) => void;
  onDismissAdrDraft: () => void;
}

function statusDotClass(state: AcpSessionStatus['state']): string {
  if (state === 'connected' || state === 'streaming') return 'connected';
  if (state === 'connecting') return 'connecting';
  return 'disconnected';
}

function diffStatusClass(status: string): string {
  const normalized = status.trim().toLowerCase();
  if (normalized === 'approved') return 'is-approved';
  if (normalized === 'rejected') return 'is-rejected';
  if (normalized === 'validated') return 'is-validated';
  return 'is-pending';
}

export function AcpChatPanel({
  presets,
  selectedPresetId,
  onSelectPreset,
  sessionStatus,
  messages,
  selectedElementIds,
  selectedEdgeIds,
  activeViewKey,
  diffs,
  activeDiffId,
  latestAdrDraft,
  error,
  onConnect,
  onDisconnect,
  onSendPrompt,
  onCancelPrompt,
  onOpenDiff,
  onDismissAdrDraft
}: AcpChatPanelProps) {
  const [promptText, setPromptText] = useState<string>('');
  const [customCommand, setCustomCommand] = useState<string>('');
  const [customArgsText, setCustomArgsText] = useState<string>('');
  const transcriptEndRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    transcriptEndRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [messages]);

  const isConnected =
    sessionStatus.state === 'connected' || sessionStatus.state === 'streaming';
  const isConnecting = sessionStatus.state === 'connecting';
  const isStreaming = sessionStatus.state === 'streaming';

  const activePreset = presets.find((p) => p.id === selectedPresetId) ?? null;
  const pendingDiffCount = diffs.filter((d) => {
    const s = d.status.trim().toLowerCase();
    return s === '' || s === 'pending' || s === 'validated';
  }).length;

  const handleToggleConnection = () => {
    if (isConnected || isConnecting) {
      onDisconnect();
      return;
    }
    if (selectedPresetId === 'custom' && customCommand.trim().length > 0) {
      const parsedArgs = customArgsText
        .trim()
        .split(/\s+/)
        .filter((token) => token.length > 0);
      onConnect(selectedPresetId, customCommand.trim(), parsedArgs);
    } else {
      onConnect(selectedPresetId);
    }
  };

  const handleSubmit = () => {
    const trimmed = promptText.trim();
    if (!trimmed || !isConnected || isStreaming) return;
    onSendPrompt(trimmed);
    setPromptText('');
  };

  return (
    <div className="acp-panel" aria-label="ACP Agent Panel">
      <div className="acp-session-bar">
        <div className="acp-session-row">
          <select
            aria-label="Select ACP agent preset"
            className="acp-preset-select"
            value={selectedPresetId}
            onChange={(e) => onSelectPreset(e.target.value)}
            disabled={isConnected || isConnecting}
          >
            {presets.length === 0 ? (
              <option value={selectedPresetId}>Loading presets...</option>
            ) : (
              presets.map((preset) => (
                <option key={preset.id} value={preset.id}>
                  {preset.label}
                </option>
              ))
            )}
          </select>

          <button
            type="button"
            className={`inspector-action-btn ${isConnected ? '' : 'is-primary'}`}
            onClick={handleToggleConnection}
            disabled={isConnecting}
          >
            {isConnecting ? 'Connecting...' : isConnected ? 'Disconnect' : 'Connect'}
          </button>
        </div>

        {selectedPresetId === 'custom' && !isConnected && (
          <div className="acp-custom-cmd">
            <input
              type="text"
              className="acp-input"
              value={customCommand}
              onChange={(e) => setCustomCommand(e.target.value)}
              placeholder="Custom command (e.g., npx)"
              aria-label="Custom ACP agent command"
            />
            <input
              type="text"
              className="acp-input"
              value={customArgsText}
              onChange={(e) => setCustomArgsText(e.target.value)}
              placeholder="Args (space-separated)"
              aria-label="Custom ACP agent arguments"
            />
          </div>
        )}

        <div className="acp-status-line">
          <span className={`status-dot ${statusDotClass(sessionStatus.state)}`} />
          <span className="acp-status-text">
            {sessionStatus.state}
            {sessionStatus.detail ? ` · ${sessionStatus.detail}` : ''}
          </span>
        </div>

        {activePreset?.description && (
          <div className="acp-preset-desc">{activePreset.description}</div>
        )}
      </div>

      {error && (
        <div className="inspector-error-box" role="alert">
          {error}
        </div>
      )}

      {latestAdrDraft && (
        <div className="acp-adr-card" role="status">
          <div className="acp-adr-card-head">
            <strong>ADR Draft: {latestAdrDraft.path}</strong>
            <button
              type="button"
              className="mini-switch-btn"
              onClick={onDismissAdrDraft}
            >
              Dismiss
            </button>
          </div>
          <div className="acp-adr-card-meta">
            Status: {latestAdrDraft.status} · #{String(latestAdrDraft.number)}
          </div>
          <pre className="acp-adr-preview">
            <code>{latestAdrDraft.content}</code>
          </pre>
        </div>
      )}

      <section className="acp-diffs-section" aria-label="Staged Diff Queue">
        <div className="inspector-section-header">
          <h2 className="inspector-section-title">Pending Diffs</h2>
          <span className="inspector-count-pill">
            {pendingDiffCount} / {diffs.length}
          </span>
        </div>

        {diffs.length === 0 ? (
          <div className="inspector-empty">
            No staged diffs yet. Agent file edits are intercepted here for review before writing to disk.
          </div>
        ) : (
          <div className="acp-diff-list">
            {diffs.map((diff) => {
              const isSelected = diff.id === activeDiffId;
              return (
                <button
                  key={diff.id}
                  type="button"
                  className={`acp-diff-item ${isSelected ? 'is-active' : ''}`}
                  onClick={() => onOpenDiff(diff.id)}
                >
                  <div className="acp-diff-item-top">
                    <span className="acp-diff-path" title={diff.targetPath}>
                      {diff.targetPath}
                    </span>
                    <span className={`diff-status-badge ${diffStatusClass(diff.status)}`}>
                      {diff.status}
                    </span>
                  </div>
                  <div className="acp-diff-item-meta">
                    <span>{diff.targetKind.toUpperCase()}</span>
                    <span>
                      <span className="diff-stat-add">+{diff.addedLines}</span>{' '}
                      <span className="diff-stat-del">-{diff.removedLines}</span>
                    </span>
                  </div>
                </button>
              );
            })}
          </div>
        )}
      </section>

      <section className="acp-transcript" aria-label="ACP Agent Transcript">
        {messages.length === 0 ? (
          <div className="inspector-empty">
            Connect an ACP agent and send an architecture prompt. All writes are staged as diffs.
          </div>
        ) : (
          messages.map((msg) => (
            <div key={msg.id} className={`acp-msg is-${msg.role}`}>
              <div className="acp-msg-meta">
                <span className="acp-msg-role">
                  {msg.role === 'user' ? 'You' : msg.role === 'agent' ? 'ACP Agent' : 'System'}
                </span>
                {msg.streaming && <span className="inspector-sync-pill">Streaming...</span>}
              </div>
              <div className="acp-msg-body">{msg.text}</div>
            </div>
          ))
        )}
        <div ref={transcriptEndRef} />
      </section>

      <div className="acp-composer">
        <div className="acp-context-badge" aria-label="Active selection context">
          <span className="acp-context-pill">
            View: {activeViewKey || 'none'}
          </span>
          <span className="acp-context-pill">
            Selection: {selectedElementIds.length} nodes · {selectedEdgeIds.length} edges
          </span>
        </div>

        <textarea
          className="acp-prompt-input"
          rows={3}
          value={promptText}
          onChange={(e) => setPromptText(e.target.value)}
          onKeyDown={(e) => {
            if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
              e.preventDefault();
              handleSubmit();
            }
          }}
          placeholder={
            isConnected
              ? 'Ask the ACP agent to propose DSL or doc updates... (Ctrl+Enter to send)'
              : 'Connect an ACP session above to send prompts'
          }
          disabled={!isConnected || isStreaming}
          aria-label="ACP agent prompt"
        />

        <div className="acp-composer-actions">
          <button
            type="button"
            className="inspector-action-btn is-primary"
            onClick={handleSubmit}
            disabled={!isConnected || isStreaming || promptText.trim().length === 0}
          >
            {isStreaming ? 'Streaming...' : 'Send'}
          </button>

          <button
            type="button"
            className="inspector-action-btn"
            onClick={onCancelPrompt}
            disabled={!isConnected || !isStreaming}
          >
            Cancel
          </button>
        </div>
      </div>
    </div>
  );
}
