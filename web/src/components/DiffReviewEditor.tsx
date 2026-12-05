import { useState } from 'react';
import { DiffEditor } from '@monaco-editor/react';
import type { StagedDiffProposal } from '../types';

export interface DiffReviewEditorProps {
  proposal: StagedDiffProposal;
  busy?: boolean;
  error?: string | null;
  onApprove: (diffId: string) => void;
  onReject: (diffId: string, reason: string) => void;
  onDraftAdr: (proposal: StagedDiffProposal) => void;
  onClose: () => void;
}

function inferDiffLanguage(proposal: StagedDiffProposal): string {
  const kind = proposal.targetKind.trim().toLowerCase();
  const pathLower = proposal.targetPath.trim().toLowerCase();
  if (kind === 'dsl' || pathLower.endsWith('.dsl')) {
    return 'structurizr-dsl';
  }
  if (kind === 'doc' || pathLower.endsWith('.md') || pathLower.endsWith('.markdown')) {
    return 'markdown';
  }
  if (pathLower.endsWith('.json')) {
    return 'json';
  }
  return 'plaintext';
}

function statusBadgeClass(status: string): string {
  const normalized = status.trim().toLowerCase();
  if (normalized === 'approved') return 'is-approved';
  if (normalized === 'rejected') return 'is-rejected';
  if (normalized === 'validated') return 'is-validated';
  return 'is-pending';
}

export function DiffReviewEditor({
  proposal,
  busy = false,
  error = null,
  onApprove,
  onReject,
  onDraftAdr,
  onClose
}: DiffReviewEditorProps) {
  const [rejectReason, setRejectReason] = useState<string>('');
  const [showRejectInput, setShowRejectInput] = useState<boolean>(false);

  const normalizedStatus = proposal.status.trim().toLowerCase();
  const isResolved = normalizedStatus === 'approved' || normalizedStatus === 'rejected';
  const language = inferDiffLanguage(proposal);

  const handleRejectClick = () => {
    if (!showRejectInput) {
      setShowRejectInput(true);
      return;
    }
    onReject(proposal.id, rejectReason.trim() || 'Rejected in Studio review');
  };

  return (
    <section
      className="diff-review-overlay"
      aria-label={`Diff Review for ${proposal.targetPath}`}
    >
      <header className="diff-review-header">
        <div className="diff-review-meta">
          <span className="diff-review-kind">{proposal.targetKind.toUpperCase()}</span>
          <span className="diff-review-path" title={proposal.targetPath}>
            {proposal.targetPath}
          </span>
          <span className="diff-review-stats" aria-label="Diff line statistics">
            <span className="diff-stat-add">+{proposal.addedLines}</span>
            <span className="diff-stat-sep">/</span>
            <span className="diff-stat-del">-{proposal.removedLines}</span>
          </span>
          <span className={`diff-status-badge ${statusBadgeClass(proposal.status)}`}>
            {proposal.status}
          </span>
        </div>

        <div className="diff-review-actions">
          <button
            type="button"
            className="btn diff-btn-approve"
            onClick={() => onApprove(proposal.id)}
            disabled={busy || isResolved}
            title="Validate and write this staged change to disk"
          >
            {busy ? 'Applying...' : 'Approve'}
          </button>

          <button
            type="button"
            className="btn diff-btn-reject"
            onClick={handleRejectClick}
            disabled={busy || isResolved}
            title="Reject this staged change without touching disk"
          >
            {showRejectInput ? 'Confirm Reject' : 'Reject'}
          </button>

          <button
            type="button"
            className="btn"
            onClick={() => onDraftAdr(proposal)}
            disabled={busy}
            title="Generate a deterministic MADR draft from this change"
          >
            Draft ADR
          </button>

          <button
            type="button"
            className="btn"
            onClick={onClose}
            title="Close diff review editor"
          >
            Close
          </button>
        </div>
      </header>

      {showRejectInput && !isResolved && (
        <div className="diff-reject-bar">
          <input
            type="text"
            className="diff-reject-input"
            value={rejectReason}
            onChange={(e) => setRejectReason(e.target.value)}
            placeholder="Optional rejection reason (e.g., violates layer boundary)"
            aria-label="Rejection reason"
          />
          <button
            type="button"
            className="mini-switch-btn"
            onClick={() => {
              setShowRejectInput(false);
              setRejectReason('');
            }}
          >
            Cancel
          </button>
        </div>
      )}

      {error && (
        <div className="diff-review-error" role="alert">
          {error}
        </div>
      )}

      <div className="diff-review-editor-body">
        <DiffEditor
          height="100%"
          language={language}
          theme="chaldeas-drafting"
          original={proposal.originalContent}
          modified={proposal.proposedContent}
          options={{
            readOnly: true,
            renderSideBySide: true,
            minimap: { enabled: false },
            fontFamily: "'JetBrains Mono', ui-monospace, monospace",
            fontSize: 12.5,
            lineHeight: 20,
            scrollBeyondLastLine: false,
            automaticLayout: true,
            originalEditable: false
          }}
        />
      </div>
    </section>
  );
}
