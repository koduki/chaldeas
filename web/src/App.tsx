import { useCallback, useEffect, useRef, useState } from 'react';
import { ChaldeasRpcClient, type ConnectionState } from './rpcClient';
import type { ExternalChangeNotification, SessionInfo, WorkspaceState } from './types';
import { DslEditor } from './components/DslEditor';
import { StudioCanvas } from './components/StudioCanvas';

export function App() {
  const [session, setSession] = useState<SessionInfo | null>(null);
  const [connection, setConnection] = useState<ConnectionState>('connecting');
  const [dslText, setDslText] = useState<string>('');
  const [savedDslText, setSavedDslText] = useState<string>('');
  const [workspaceState, setWorkspaceState] = useState<WorkspaceState | null>(null);
  const [activeViewKey, setActiveViewKey] = useState<string>('');
  const [parseError, setParseError] = useState<string | null>(null);
  const [saving, setSaving] = useState<boolean>(false);
  const [layoutStatus, setLayoutStatus] = useState<string>('');
  const [showInspections, setShowInspections] = useState<boolean>(false);
  const [externalNotice, setExternalNotice] = useState<ExternalChangeNotification | null>(null);
  const [editorWidthPct, setEditorWidthPct] = useState<number>(38);
  const [isResizing, setIsResizing] = useState<boolean>(false);

  const clientRef = useRef<ChaldeasRpcClient | null>(null);
  const previewTimerRef = useRef<number | null>(null);
  const dslRef = useRef<string>('');
  const savedDslRef = useRef<string>('');
  const activeViewKeyRef = useRef<string>('');

  dslRef.current = dslText;
  savedDslRef.current = savedDslText;
  activeViewKeyRef.current = activeViewKey;

  const isDirty = dslText !== savedDslText;

  const loadFromDisk = useCallback(async (viewKey?: string) => {
    const client = clientRef.current;
    if (!client) return;
    try {
      const loaded = await client.loadWorkspace(viewKey);
      setDslText(loaded.dsl);
      setSavedDslText(loaded.dsl);
      setWorkspaceState(loaded.state);
      setActiveViewKey(loaded.state.activeViewKey);
      setParseError(null);
      setExternalNotice(null);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    }
  }, []);

  useEffect(() => {
    const client = new ChaldeasRpcClient(
      (state) => setConnection(state),
      (notif) => {
        if (dslRef.current === savedDslRef.current) {
          // Editor is clean: reload automatically so external IDE/AI edits reflect live
          void loadFromDisk(activeViewKeyRef.current || undefined);
        } else {
          setExternalNotice(notif);
        }
      }
    );
    clientRef.current = client;

    client
      .connect()
      .then((info) => {
        setSession(info);
        return loadFromDisk();
      })
      .catch((err) => {
        setParseError(err instanceof Error ? err.message : String(err));
      });

    return () => {
      if (previewTimerRef.current !== null) {
        window.clearTimeout(previewTimerRef.current);
      }
      client.disconnect();
    };
  }, [loadFromDisk]);

  const triggerPreview = useCallback(
    async (dsl: string, viewKey?: string) => {
      const client = clientRef.current;
      if (!client) return;
      try {
        const nextState = await client.previewDsl(dsl, viewKey);
        setWorkspaceState(nextState);
        setActiveViewKey(nextState.activeViewKey);
        setParseError(null);
      } catch (err) {
        setParseError(err instanceof Error ? err.message : String(err));
      }
    },
    []
  );

  const handleDslChange = useCallback(
    (nextDsl: string) => {
      setDslText(nextDsl);
      if (previewTimerRef.current !== null) {
        window.clearTimeout(previewTimerRef.current);
      }
      previewTimerRef.current = window.setTimeout(() => {
        void triggerPreview(nextDsl, activeViewKeyRef.current || undefined);
      }, 300);
    },
    [triggerPreview]
  );

  const handleSaveDsl = useCallback(async () => {
    const client = clientRef.current;
    if (!client) return;
    setSaving(true);
    try {
      const nextState = await client.saveDsl(dslRef.current, activeViewKeyRef.current || undefined);
      setSavedDslText(dslRef.current);
      setWorkspaceState(nextState);
      setActiveViewKey(nextState.activeViewKey);
      setParseError(null);
      setLayoutStatus('Saved workspace.dsl');
      window.setTimeout(() => setLayoutStatus(''), 2000);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  }, []);

  const handleSwitchView = useCallback(
    (nextViewKey: string) => {
      setActiveViewKey(nextViewKey);
      void triggerPreview(dslRef.current, nextViewKey);
    },
    [triggerPreview]
  );

  const handlePersistPositions = useCallback(
    async (viewKey: string, positions: Array<{ id: string; x: number; y: number }>) => {
      const client = clientRef.current;
      if (!client) return;
      try {
        const res = await client.saveLayout(viewKey, positions, []);
        setLayoutStatus(`Pinned ${res.updatedNodeCount} nodes to workspace.json`);
        window.setTimeout(() => setLayoutStatus(''), 2200);
      } catch (err) {
        setParseError(err instanceof Error ? err.message : String(err));
      }
    },
    []
  );

  const handleResetLayout = useCallback(async () => {
    const client = clientRef.current;
    const key = activeViewKeyRef.current;
    if (!client || !key) return;
    try {
      const nextState = await client.resetLayout(key);
      setWorkspaceState(nextState);
      setActiveViewKey(nextState.activeViewKey);
      setLayoutStatus('Auto-layout restored');
      window.setTimeout(() => setLayoutStatus(''), 2000);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    }
  }, []);

  // Split pane dragging
  useEffect(() => {
    if (!isResizing) return;
    const onMove = (e: MouseEvent) => {
      const pct = Math.min(68, Math.max(22, (e.clientX / window.innerWidth) * 100));
      setEditorWidthPct(pct);
    };
    const onUp = () => setIsResizing(false);
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
    return () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
  }, [isResizing]);

  const activeGraph = workspaceState?.activeGraph ?? null;
  const breadcrumbs = activeGraph?.breadcrumbs ?? [];
  const violations = workspaceState?.violations ?? [];

  return (
    <div className="studio-shell">
      <header className="studio-header">
        <div className="header-left">
          <div className="brand-mark">
            <div className="brand-icon">Ch</div>
            <h1 className="brand-title">
              {workspaceState?.workspaceName || session?.repoName || 'Chaldeas'}
            </h1>
          </div>

          <div className="header-divider" />

          <nav className="breadcrumb-nav" aria-label="Architecture zoom hierarchy">
            {breadcrumbs.map((crumb, idx) => {
              const isLast = idx === breadcrumbs.length - 1;
              return (
                <span key={crumb.viewKey} style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                  {idx > 0 && <span className="breadcrumb-sep">/</span>}
                  <button
                    type="button"
                    className={`breadcrumb-btn ${isLast ? 'is-active' : ''}`}
                    onClick={() => handleSwitchView(crumb.viewKey)}
                  >
                    {crumb.label}
                  </button>
                </span>
              );
            })}
          </nav>
        </div>

        <div className="header-right">
          <select
            aria-label="Select architecture view"
            className="view-select"
            value={activeViewKey}
            onChange={(e) => handleSwitchView(e.target.value)}
          >
            {(workspaceState?.views ?? []).map((v) => (
              <option key={v.key} value={v.key}>
                [{v.viewType}] {v.title} ({v.nodeCount})
              </option>
            ))}
          </select>

          <button
            type="button"
            className="btn"
            onClick={() => void handleResetLayout()}
            disabled={!activeViewKey}
            title="Reset manual positions in workspace.json for this view"
          >
            Auto-Layout
          </button>

          <button
            type="button"
            className="btn"
            onClick={() => setShowInspections((prev) => !prev)}
            title="Toggle Structurizr inspection results"
          >
            Inspections ({violations.length})
          </button>

          <button
            type="button"
            className={`btn ${isDirty ? 'btn-accent' : 'btn-primary'}`}
            onClick={() => void handleSaveDsl()}
            disabled={saving || !isDirty}
          >
            {saving ? 'Saving...' : isDirty ? 'Save DSL *' : 'Saved'}
          </button>

          <div className="metric-chip" title="Server parse + NGJ layout merge latency">
            <span className={`status-dot ${connection}`} />
            <span>{workspaceState ? `${workspaceState.parseTimeMs} ms` : '--'}</span>
          </div>
        </div>
      </header>

      <main className="studio-body">
        <section className="editor-pane" style={{ width: `${editorWidthPct}%` }}>
          <div className="pane-subheader">
            <div>
              <span className="pane-path">{session?.dslPath ?? 'docs/architecture/workspace.dsl'}</span>
              {isDirty && <span className="dirty-badge">Unsaved · live preview</span>}
            </div>
            <span>{layoutStatus || '300ms debounce'}</span>
          </div>

          <div className="editor-container">
            <DslEditor value={dslText} onChange={handleDslChange} onSave={() => void handleSaveDsl()} />
          </div>

          {parseError && (
            <div className="error-banner" role="alert">
              {parseError}
            </div>
          )}
        </section>

        <div
          className={`split-handle ${isResizing ? 'is-dragging' : ''}`}
          onMouseDown={() => setIsResizing(true)}
          role="separator"
          aria-orientation="vertical"
          aria-label="Resize editor and canvas panes"
        />

        <section className="canvas-pane">
          <div className="pane-subheader">
            <div>
              <span className="pane-path">
                {activeGraph ? `${activeGraph.viewType} · ${activeGraph.key}` : 'No view selected'}
              </span>
            </div>
            <span>
              {activeGraph ? `${activeGraph.nodes.length} nodes · ${activeGraph.edges.length} edges` : ''}
            </span>
          </div>

          {externalNotice && (
            <div className="sync-toast" role="status">
              <span>
                External update detected in <code>{externalNotice.file}</code>
              </span>
              <button type="button" onClick={() => void loadFromDisk(activeViewKey || undefined)}>
                Reload
              </button>
              <button type="button" onClick={() => setExternalNotice(null)}>
                Dismiss
              </button>
            </div>
          )}

          {showInspections && (
            <aside className="inspections-drawer" aria-label="Structurizr Inspections">
              <div className="inspections-header">
                <span>Structurizr Inspections ({violations.length})</span>
                <button type="button" className="btn" onClick={() => setShowInspections(false)}>
                  Close
                </button>
              </div>
              <div className="inspections-list">
                {violations.length === 0 ? (
                  <div className="inspection-item">No inspection violations found.</div>
                ) : (
                  violations.map((v, idx) => (
                    <div key={`${v.type}-${idx}`} className="inspection-item">
                      <span className={`inspection-badge ${v.severity}`}>{v.severity}</span>
                      <strong>{v.type}</strong>
                      <div style={{ marginTop: 4 }}>{v.message}</div>
                    </div>
                  ))
                )}
              </div>
            </aside>
          )}

          <StudioCanvas
            graph={activeGraph}
            onZoomIn={handleSwitchView}
            onPersistPositions={(viewKey, pos) => void handlePersistPositions(viewKey, pos)}
          />
        </section>
      </main>
    </div>
  );
}
