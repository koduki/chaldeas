import { useEffect, useRef, useState } from 'react';
import type { DslValidationResult, SelectionContextResult } from '../types';

interface SelectionInspectorProps {
  viewKey: string;
  selectedNodeIds: string[];
  selectedEdgeIds: string[];
  selectionContext: SelectionContextResult | null;
  loading: boolean;
  error: string | null;
  validationResult: DslValidationResult | null;
  validating: boolean;
  onValidateDsl: () => void;
  onOpenDoc: (path: string) => void;
  onClose?: () => void;
}

type CopyKind = 'prompt' | 'json' | null;

function adrStatusClass(status: string): string {
  const normalized = status.trim().toLowerCase();
  if (normalized.includes('accept')) return 'status-accepted';
  if (normalized.includes('propos') || normalized.includes('draft')) return 'status-proposed';
  if (normalized.includes('supersed') || normalized.includes('deprecat')) return 'status-superseded';
  return 'status-neutral';
}

export function SelectionInspector({
  viewKey,
  selectedNodeIds,
  selectedEdgeIds,
  selectionContext,
  loading,
  error,
  validationResult,
  validating,
  onValidateDsl,
  onOpenDoc,
  onClose
}: SelectionInspectorProps) {
  const [copiedKind, setCopiedKind] = useState<CopyKind>(null);
  const [copyError, setCopyError] = useState<string | null>(null);
  const copyTimerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current);
      }
    };
  }, []);

  const handleCopy = async (kind: 'prompt' | 'json') => {
    if (!selectionContext) return;
    const text =
      kind === 'prompt'
        ? selectionContext.promptSummary
        : JSON.stringify(selectionContext, null, 2);
    try {
      await navigator.clipboard.writeText(text);
      setCopyError(null);
      setCopiedKind(kind);
      if (copyTimerRef.current !== null) {
        window.clearTimeout(copyTimerRef.current);
      }
      copyTimerRef.current = window.setTimeout(() => {
        setCopiedKind(null);
      }, 1800);
    } catch (err) {
      setCopyError(err instanceof Error ? err.message : 'Clipboard write failed');
    }
  };

  const selectedNodes = selectionContext?.selectedNodes ?? [];
  const selectedEdges = selectionContext?.selectedEdges ?? [];
  const incomingRelations = selectionContext?.incomingRelations ?? [];
  const outgoingRelations = selectionContext?.outgoingRelations ?? [];
  const dslExcerpts = selectionContext?.dslExcerpts ?? [];
  const linkedDocs = selectionContext?.linkedDocs ?? [];
  const violations = selectionContext?.violations ?? [];

  const totalSelected = selectedNodeIds.length + selectedEdgeIds.length;
  const selectionLabel =
    totalSelected === 0
      ? 'View scope (0 selected)'
      : `${selectedNodeIds.length} ${selectedNodeIds.length === 1 ? 'node' : 'nodes'} · ${selectedEdgeIds.length} ${selectedEdgeIds.length === 1 ? 'edge' : 'edges'}`;

  return (
    <aside className="inspector-pane" aria-label="AI Selection Context Inspector">
      <div className="pane-subheader inspector-header">
        <div className="inspector-header-title">
          <span className="pane-path">AI Context</span>
          {viewKey && <span className="inspector-view-pill">{viewKey}</span>}
        </div>
        <div className="inspector-header-right">
          {loading && <span className="inspector-sync-pill">Syncing…</span>}
          {onClose && (
            <button
              type="button"
              className="mini-switch-btn"
              onClick={onClose}
              title="Hide AI Context inspector"
            >
              Hide
            </button>
          )}
        </div>
      </div>

      <div className="inspector-summary-bar">
        <span className="inspector-summary-meta">{selectionLabel}</span>
        {selectionContext?.viewTitle && (
          <span className="inspector-summary-view" title={selectionContext.viewTitle}>
            {selectionContext.viewTitle}
          </span>
        )}
      </div>

      <div className="inspector-actions">
        <button
          type="button"
          className="inspector-action-btn is-primary"
          onClick={onValidateDsl}
          disabled={validating}
        >
          {validating ? 'Validating…' : 'Validate DSL'}
        </button>
        <button
          type="button"
          className={`inspector-action-btn ${copiedKind === 'prompt' ? 'is-copied' : ''}`}
          onClick={() => void handleCopy('prompt')}
          disabled={!selectionContext}
          title="Copy Markdown promptSummary to clipboard"
        >
          {copiedKind === 'prompt' ? 'Copied Prompt' : 'Copy AI Context (Prompt)'}
        </button>
        <button
          type="button"
          className={`inspector-action-btn ${copiedKind === 'json' ? 'is-copied' : ''}`}
          onClick={() => void handleCopy('json')}
          disabled={!selectionContext}
          title="Copy structured SelectionContextResult JSON to clipboard"
        >
          {copiedKind === 'json' ? 'Copied JSON' : 'Copy AI Context (JSON)'}
        </button>
      </div>

      {copyError && (
        <div className="inspector-error-box" role="alert">
          {copyError}
        </div>
      )}

      <div className="inspector-scroll">
        {validationResult && (
          <section
            className={`inspector-validation-card ${validationResult.valid ? 'is-valid' : 'is-invalid'}`}
            aria-label="DSL Validation Result"
          >
            <div className="inspector-validation-head">
              <span
                className={`inspector-validation-badge ${validationResult.valid ? 'is-valid' : 'is-invalid'}`}
              >
                {validationResult.valid ? 'Valid' : 'Invalid'}
              </span>
              <span className="inspector-validation-stats">
                {validationResult.viewCount} views · {validationResult.violationCount} violations
              </span>
            </div>
            {validationResult.workspaceName && (
              <div className="inspector-validation-ws">{validationResult.workspaceName}</div>
            )}
            {validationResult.parseError && (
              <pre className="inspector-error-pre">
                <code>{validationResult.parseError}</code>
              </pre>
            )}
            {validationResult.violations.length > 0 && (
              <div className="inspector-stack">
                {validationResult.violations.map((v, idx) => (
                  <div key={`${v.type}-${idx}`} className="inspection-item">
                    <span className={`inspection-badge ${v.severity}`}>{v.severity}</span>
                    <strong>{v.type}</strong>
                    <div className="inspector-violation-msg">{v.message}</div>
                  </div>
                ))}
              </div>
            )}
          </section>
        )}

        {error && (
          <div className="inspector-error-box" role="alert">
            {error}
          </div>
        )}

        {!viewKey ? (
          <div className="inspector-empty">
            Select an architecture view to inspect selection context, DSL excerpts, and linked ADRs.
          </div>
        ) : loading && !selectionContext ? (
          <div className="inspector-loading-banner">Loading selection context…</div>
        ) : !selectionContext ? (
          <div className="inspector-empty">
            Selection context is unavailable. Click an element or validate the DSL to refresh.
          </div>
        ) : (
          <>
            <section className="inspector-section" aria-label="Selected Elements and Relationships">
              <div className="inspector-section-header">
                <h2 className="inspector-section-title">Selected Elements &amp; Relationships</h2>
                <span className="inspector-count-pill">
                  {selectedNodes.length + selectedEdges.length}
                </span>
              </div>

              {selectedNodes.length === 0 && selectedEdges.length === 0 ? (
                <div className="inspector-empty">
                  Click or Shift+Drag elements/edges on the canvas to scope context. Showing view-level context.
                </div>
              ) : (
                <div className="inspector-stack">
                  {selectedNodes.map((node) => (
                    <div key={node.id} className="inspector-card">
                      <div className="inspector-card-top">
                        <strong className="inspector-card-title">{node.name}</strong>
                        <span className="inspector-kind-pill">{node.kind}</span>
                      </div>
                      <div className="inspector-card-meta">
                        {node.canonicalName || node.id}
                        {node.technology ? ` · ${node.technology}` : ''}
                      </div>
                      {node.description && (
                        <p className="inspector-card-desc">{node.description}</p>
                      )}
                      {node.tags.length > 0 && (
                        <div className="inspector-tag-row">
                          {node.tags.map((tag) => (
                            <span key={`${node.id}-${tag}`} className="inspector-tag">
                              {tag}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>
                  ))}

                  {selectedEdges.map((edge) => (
                    <div key={edge.id} className="inspector-card">
                      <div className="inspector-card-top">
                        <strong className="inspector-card-title">
                          {edge.sourceName} → {edge.targetName}
                        </strong>
                        <span className="inspector-kind-pill">Edge</span>
                      </div>
                      {edge.technology && (
                        <div className="inspector-card-meta">{edge.technology}</div>
                      )}
                      {edge.description && (
                        <p className="inspector-card-desc">{edge.description}</p>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </section>

            <section className="inspector-section" aria-label="Neighbor Relations">
              <div className="inspector-section-header">
                <h2 className="inspector-section-title">Neighbor Relations</h2>
                <span className="inspector-count-pill">
                  {incomingRelations.length + outgoingRelations.length}
                </span>
              </div>

              {incomingRelations.length === 0 && outgoingRelations.length === 0 ? (
                <div className="inspector-empty">No neighbor relations for current selection.</div>
              ) : (
                <div className="inspector-stack">
                  {incomingRelations.map((rel) => (
                    <div key={`in-${rel.edgeId}-${rel.peerNodeId}`} className="inspector-relation-item">
                      <div className="inspector-relation-top">
                        <span className="inspector-dir-badge is-in">IN</span>
                        <span className="inspector-relation-label">
                          {rel.peerName} → {rel.anchorName}
                        </span>
                      </div>
                      <div className="inspector-card-meta">
                        {rel.peerKind}
                        {rel.technology ? ` · ${rel.technology}` : ''}
                      </div>
                      {rel.description && (
                        <div className="inspector-relation-desc">{rel.description}</div>
                      )}
                    </div>
                  ))}
                  {outgoingRelations.map((rel) => (
                    <div key={`out-${rel.edgeId}-${rel.peerNodeId}`} className="inspector-relation-item">
                      <div className="inspector-relation-top">
                        <span className="inspector-dir-badge is-out">OUT</span>
                        <span className="inspector-relation-label">
                          {rel.anchorName} → {rel.peerName}
                        </span>
                      </div>
                      <div className="inspector-card-meta">
                        {rel.peerKind}
                        {rel.technology ? ` · ${rel.technology}` : ''}
                      </div>
                      {rel.description && (
                        <div className="inspector-relation-desc">{rel.description}</div>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </section>

            <section className="inspector-section" aria-label="DSL Excerpts">
              <div className="inspector-section-header">
                <h2 className="inspector-section-title">DSL Excerpts</h2>
                <span className="inspector-count-pill">{dslExcerpts.length}</span>
              </div>

              {dslExcerpts.length === 0 ? (
                <div className="inspector-empty">No matching DSL excerpts found.</div>
              ) : (
                <div className="inspector-stack">
                  {dslExcerpts.map((excerpt, idx) => (
                    <div
                      key={`${excerpt.startLine}-${excerpt.endLine}-${idx}`}
                      className="inspector-excerpt-card"
                    >
                      <div className="inspector-excerpt-header">
                        <span className="inspector-line-badge">
                          L{excerpt.startLine}-L{excerpt.endLine}
                        </span>
                        <span className="inspector-excerpt-target">{excerpt.matchedTarget}</span>
                      </div>
                      <pre className="inspector-code-block">
                        <code>{excerpt.content}</code>
                      </pre>
                    </div>
                  ))}
                </div>
              )}
            </section>

            <section className="inspector-section" aria-label="Linked Docs and ADRs">
              <div className="inspector-section-header">
                <h2 className="inspector-section-title">Linked Docs &amp; ADRs</h2>
                <span className="inspector-count-pill">{linkedDocs.length}</span>
              </div>

              {linkedDocs.length === 0 ? (
                <div className="inspector-empty">No linked ADRs or specs matched this selection.</div>
              ) : (
                <div className="inspector-stack">
                  {linkedDocs.map((doc) => (
                    <button
                      key={doc.path}
                      type="button"
                      className="inspector-doc-btn"
                      onClick={() => onOpenDoc(doc.path)}
                    >
                      <div className="inspector-doc-top">
                        <span className="doc-category-pill">{doc.category}</span>
                        {doc.adrStatus && (
                          <span className={`adr-status-pill ${adrStatusClass(doc.adrStatus)}`}>
                            {doc.adrStatus}
                          </span>
                        )}
                      </div>
                      <div className="inspector-doc-title">{doc.title}</div>
                      <div className="inspector-doc-meta">{doc.path}</div>
                      {doc.matchReason && (
                        <div className="inspector-doc-reason">{doc.matchReason}</div>
                      )}
                    </button>
                  ))}
                </div>
              )}
            </section>

            <section className="inspector-section" aria-label="Inspection Violations">
              <div className="inspector-section-header">
                <h2 className="inspector-section-title">Inspection Violations</h2>
                <span className="inspector-count-pill">{violations.length}</span>
              </div>

              {violations.length === 0 ? (
                <div className="inspector-empty">No inspection violations in this scope.</div>
              ) : (
                <div className="inspector-stack">
                  {violations.map((v, idx) => (
                    <div key={`${v.type}-${idx}`} className="inspection-item">
                      <span className={`inspection-badge ${v.severity}`}>{v.severity}</span>
                      <strong>{v.type}</strong>
                      <div className="inspector-violation-msg">{v.message}</div>
                    </div>
                  ))}
                </div>
              )}
            </section>
          </>
        )}
      </div>
    </aside>
  );
}
