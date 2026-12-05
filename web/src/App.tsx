import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ReactFlowProvider } from '@xyflow/react';
import { ChaldeasRpcClient, type ConnectionState } from './rpcClient';
import type {
  AcpAgentPreset,
  AcpChatMessage,
  AcpConnectionState,
  AcpSessionStatus,
  AdrDraft,
  AppMode,
  DocDocument,
  DocsCatalog,
  DslValidationResult,
  ExternalChangeNotification,
  Phase3bWsEvent,
  Point,
  RightPaneTab,
  SelectionContextResult,
  SessionInfo,
  StagedDiffProposal,
  VisualMode,
  WorkspaceState
} from './types';
import { AcpChatPanel } from './components/AcpChatPanel';
import { DiffReviewEditor } from './components/DiffReviewEditor';
import { DslEditor } from './components/DslEditor';
import { MarkdownLiveViewer } from './components/MarkdownLiveViewer';
import { NavigationTree } from './components/NavigationTree';
import { SelectionInspector } from './components/SelectionInspector';
import { StudioCanvas } from './components/StudioCanvas';

type ActiveTarget = { kind: 'view'; key: string } | { kind: 'doc'; path: string };
type StudioEditorTarget = 'dsl' | 'doc';

function mapAcpStatusToState(status: string, prevState: AcpConnectionState): AcpConnectionState {
  const normalized = status.trim().toLowerCase();
  if (normalized.includes('disconnect') || normalized === 'closed') {
    return 'disconnected';
  }
  if (
    normalized.includes('stream') ||
    normalized.includes('prompt') ||
    normalized.includes('running') ||
    normalized.includes('busy') ||
    normalized === 'update' ||
    normalized === 'cancelling'
  ) {
    return 'streaming';
  }
  if (normalized.includes('connect')) {
    return normalized.includes('ing') ? 'connecting' : 'connected';
  }
  if (normalized.includes('idle') || normalized.includes('ready') || normalized.includes('done') || normalized.includes('cancel')) {
    return 'connected';
  }
  if (normalized.includes('error') || normalized.includes('fail')) {
    return 'error';
  }
  return prevState;
}

export function App() {
  const [appMode, setAppMode] = useState<AppMode>('portal');
  const [visualMode, setVisualMode] = useState<VisualMode>('c4');
  const [studioTarget, setStudioTarget] = useState<StudioEditorTarget>('dsl');
  const [showSidebarInStudio, setShowSidebarInStudio] = useState<boolean>(false);

  const [session, setSession] = useState<SessionInfo | null>(null);
  const [connection, setConnection] = useState<ConnectionState>('connecting');

  // Architecture DSL state
  const [dslText, setDslText] = useState<string>('');
  const [savedDslText, setSavedDslText] = useState<string>('');
  const [workspaceState, setWorkspaceState] = useState<WorkspaceState | null>(null);
  const [activeViewKey, setActiveViewKey] = useState<string>('');

  // Phase 3a: Multi-selection context & validation inspector state
  const [selectedNodeIds, setSelectedNodeIds] = useState<string[]>([]);
  const [selectedEdgeIds, setSelectedEdgeIds] = useState<string[]>([]);
  const [selectionContext, setSelectionContext] = useState<SelectionContextResult | null>(null);
  const [selectionLoading, setSelectionLoading] = useState<boolean>(false);
  const [selectionError, setSelectionError] = useState<string | null>(null);
  const [validationResult, setValidationResult] = useState<DslValidationResult | null>(null);
  const [validatingDsl, setValidatingDsl] = useState<boolean>(false);
  const [inspectorOpen, setInspectorOpen] = useState<boolean>(true);
  const [rightPaneTab, setRightPaneTab] = useState<RightPaneTab>('inspector');

  // Phase 3b: ACP Agent, Staged Diff Review & ADR Draft state
  const [acpPresets, setAcpPresets] = useState<AcpAgentPreset[]>([]);
  const [selectedPresetId, setSelectedPresetId] = useState<string>('codex');
  const [acpSessionStatus, setAcpSessionStatus] = useState<AcpSessionStatus>({
    sessionId: null,
    presetId: 'codex',
    state: 'disconnected',
    detail: 'Not connected'
  });
  const [acpMessages, setAcpMessages] = useState<AcpChatMessage[]>([]);
  const [acpError, setAcpError] = useState<string | null>(null);
  const [stagedDiffs, setStagedDiffs] = useState<StagedDiffProposal[]>([]);
  const [activeDiffId, setActiveDiffId] = useState<string | null>(null);
  const [diffActionBusy, setDiffActionBusy] = useState<boolean>(false);
  const [diffActionError, setDiffActionError] = useState<string | null>(null);
  const [latestAdrDraft, setLatestAdrDraft] = useState<AdrDraft | null>(null);

  // Docs & ADR Portal state
  const [docsCatalog, setDocsCatalog] = useState<DocsCatalog | null>(null);
  const [activeDoc, setActiveDoc] = useState<DocDocument | null>(null);
  const [docDraftText, setDocDraftText] = useState<string>('');
  const [savedDocText, setSavedDocText] = useState<string>('');
  const [activeTarget, setActiveTarget] = useState<ActiveTarget>({ kind: 'view', key: '' });

  // UI & status state
  const [parseError, setParseError] = useState<string | null>(null);
  const [saving, setSaving] = useState<boolean>(false);
  const [layoutStatus, setLayoutStatus] = useState<string>('');
  const [showInspections, setShowInspections] = useState<boolean>(false);
  const [externalNotice, setExternalNotice] = useState<ExternalChangeNotification | null>(null);
  const [editorWidthPct, setEditorWidthPct] = useState<number>(36);
  const [isResizing, setIsResizing] = useState<boolean>(false);

  const clientRef = useRef<ChaldeasRpcClient | null>(null);
  const previewTimerRef = useRef<number | null>(null);
  const dslRef = useRef<string>('');
  const savedDslRef = useRef<string>('');
  const docDraftRef = useRef<string>('');
  const savedDocRef = useRef<string>('');
  const activeViewKeyRef = useRef<string>('');
  const activeDocPathRef = useRef<string | null>(null);
  const initialDocSelectedRef = useRef<boolean>(false);

  dslRef.current = dslText;
  savedDslRef.current = savedDslText;
  docDraftRef.current = docDraftText;
  savedDocRef.current = savedDocText;
  activeViewKeyRef.current = activeViewKey;
  activeDocPathRef.current = activeDoc?.path ?? null;

  const isDslDirty = dslText !== savedDslText;
  const isDocDirty = activeDoc !== null && docDraftText !== savedDocText;

  const loadDocByPath = useCallback(async (docPath: string, switchToDocTarget = true) => {
    const client = clientRef.current;
    if (!client) return;
    try {
      const loaded = await client.loadDoc(docPath);
      setActiveDoc(loaded);
      setDocDraftText(loaded.content);
      setSavedDocText(loaded.content);
      if (switchToDocTarget) {
        setActiveTarget({ kind: 'doc', path: loaded.path });
      }
      setParseError(null);
      setExternalNotice(null);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    }
  }, []);

  const loadCatalog = useCallback(
    async (selectDefaultDoc = false) => {
      const client = clientRef.current;
      if (!client) return;
      try {
        const catalog = await client.loadDocsCatalog();
        setDocsCatalog(catalog);

        if (selectDefaultDoc && !initialDocSelectedRef.current) {
          const defaultDoc = catalog.specs[0] ?? catalog.overviewDocs[0] ?? catalog.adrs[0] ?? null;
          if (defaultDoc) {
            initialDocSelectedRef.current = true;
            await loadDocByPath(defaultDoc.path, true);
          }
        }
      } catch (err) {
        setParseError(err instanceof Error ? err.message : String(err));
      }
    },
    [loadDocByPath]
  );

  const loadFromDisk = useCallback(async (viewKey?: string) => {
    const client = clientRef.current;
    if (!client) return;
    try {
      const loaded = await client.loadWorkspace(viewKey);
      setDslText(loaded.dsl);
      setSavedDslText(loaded.dsl);
      setWorkspaceState(loaded.state);
      setActiveViewKey(loaded.state.activeViewKey);
      setActiveTarget((prev) =>
        prev.kind === 'view' ? { kind: 'view', key: loaded.state.activeViewKey } : prev
      );
      setParseError(null);
      setExternalNotice(null);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    }
  }, []);

  const handlePhase3bWsEvent = useCallback(
    (event: Phase3bWsEvent) => {
      if (event.type === 'acp_chunk') {
        const chunkText = event.text;
        if (!chunkText) return;
        setAcpMessages((prev) => {
          const last = prev[prev.length - 1];
          if (last && last.role === 'agent' && last.streaming) {
            return [
              ...prev.slice(0, -1),
              { ...last, text: last.text + chunkText }
            ];
          }
          return [
            ...prev,
            {
              id: `agent-${Date.now()}-${prev.length}`,
              role: 'agent',
              kind: event.kind ?? 'text',
              text: chunkText,
              timestamp: Date.now(),
              streaming: true
            }
          ];
        });
        return;
      }

      if (event.type === 'acp_status') {
        setAcpSessionStatus((prev) => ({
          sessionId: event.sessionId ?? prev.sessionId,
          presetId: prev.presetId,
          state: mapAcpStatusToState(event.status, prev.state),
          detail: event.detail ?? event.status
        }));
        if (mapAcpStatusToState(event.status, 'streaming') !== 'streaming') {
          setAcpMessages((prev) =>
            prev.map((m) => (m.streaming ? { ...m, streaming: false } : m))
          );
        }
        return;
      }

      if (event.type === 'diff_proposed') {
        setStagedDiffs((prev) => {
          const idx = prev.findIndex((d) => d.id === event.proposal.id);
          if (idx >= 0) {
            const next = [...prev];
            next[idx] = event.proposal;
            return next;
          }
          return [event.proposal, ...prev];
        });
        return;
      }

      if (event.type === 'diff_resolved') {
        setStagedDiffs((prev) =>
          prev.map((d) =>
            d.id === event.id ? { ...d, status: event.status } : d
          )
        );
        const statusLower = event.status.trim().toLowerCase();
        if (statusLower === 'approved') {
          const approvedPath = event.targetPath ?? '';
          const targetPath = approvedPath.toLowerCase();
          if (targetPath.endsWith('.md')) {
            void loadCatalog(false);
            const currentDocPath = activeDocPathRef.current;
            if (currentDocPath && approvedPath.endsWith(currentDocPath)) {
              if (docDraftRef.current === savedDocRef.current) {
                void loadDocByPath(currentDocPath, false);
              } else {
                setExternalNotice({
                  file: approvedPath,
                  timestamp: Date.now()
                });
              }
            }
          } else if (dslRef.current === savedDslRef.current) {
            void loadFromDisk(activeViewKeyRef.current || undefined);
          } else {
            setExternalNotice({
              file: approvedPath || 'workspace.dsl',
              timestamp: Date.now()
            });
          }
        }
      }
    },
    [loadCatalog, loadDocByPath, loadFromDisk]
  );

  const loadAcpBootstrap = useCallback(async () => {
    const client = clientRef.current;
    if (!client) return;
    try {
      const [agents, diffs] = await Promise.all([
        client.getAcpAgents(),
        client.listDiffs()
      ]);
      setAcpPresets(agents);
      if (agents.length > 0) {
        setSelectedPresetId((prev) =>
          agents.some((a) => a.id === prev) ? prev : agents[0].id
        );
      }
      setStagedDiffs(diffs);
    } catch {
      // ACP endpoints are optional during bootstrap
    }
  }, []);

  useEffect(() => {
    const client = new ChaldeasRpcClient(
      (state) => setConnection(state),
      (notif) => {
        const fileLower = notif.file.toLowerCase();
        if (fileLower.endsWith('.md')) {
          void loadCatalog(false);
          const currentDocPath = activeDocPathRef.current;
          if (currentDocPath && notif.file.endsWith(currentDocPath)) {
            if (docDraftRef.current === savedDocRef.current) {
              void loadDocByPath(currentDocPath, false);
            } else {
              setExternalNotice(notif);
            }
          }
          return;
        }

        if (dslRef.current === savedDslRef.current) {
          void loadFromDisk(activeViewKeyRef.current || undefined);
        } else {
          setExternalNotice(notif);
        }
      },
      handlePhase3bWsEvent
    );
    clientRef.current = client;

    client
      .connect()
      .then((info) => {
        setSession(info);
        return Promise.all([loadFromDisk(), loadCatalog(true), loadAcpBootstrap()]);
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
  }, [handlePhase3bWsEvent, loadAcpBootstrap, loadCatalog, loadDocByPath, loadFromDisk]);

  const triggerPreview = useCallback(async (dsl: string, viewKey?: string) => {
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
  }, []);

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

  const handleSaveDoc = useCallback(async () => {
    const client = clientRef.current;
    const currentDoc = activeDoc;
    if (!client || !currentDoc) return;
    setSaving(true);
    try {
      const updated = await client.saveDoc(currentDoc.path, docDraftRef.current);
      setActiveDoc(updated);
      setSavedDocText(updated.content);
      setDocDraftText(updated.content);
      setParseError(null);
      setLayoutStatus(`Saved ${currentDoc.path}`);
      window.setTimeout(() => setLayoutStatus(''), 2000);
      await loadCatalog(false);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  }, [activeDoc, loadCatalog]);

  const handleSwitchView = useCallback(
    (nextViewKey: string, nextVisualMode?: VisualMode) => {
      if (nextViewKey !== activeViewKeyRef.current) {
        setSelectedNodeIds([]);
        setSelectedEdgeIds([]);
      }
      setActiveViewKey(nextViewKey);
      setActiveTarget({ kind: 'view', key: nextViewKey });
      if (nextVisualMode) {
        setVisualMode(nextVisualMode);
      }
      if (appMode === 'studio' && studioTarget === 'doc') {
        setStudioTarget('dsl');
      }
      void triggerPreview(dslRef.current, nextViewKey);
    },
    [appMode, studioTarget, triggerPreview]
  );

  const handleSelectDoc = useCallback(
    (docPath: string) => {
      void loadDocByPath(docPath, true);
    },
    [loadDocByPath]
  );

  const handleOpenViewInStudio = useCallback(
    (viewKey: string, mode?: VisualMode) => {
      setAppMode('studio');
      setStudioTarget('dsl');
      handleSwitchView(viewKey, mode);
    },
    [handleSwitchView]
  );

  const handleEditDocInStudio = useCallback(
    async (docPath: string) => {
      if (!activeDoc || activeDoc.path !== docPath) {
        await loadDocByPath(docPath, true);
      }
      setAppMode('studio');
      setStudioTarget('doc');
    },
    [activeDoc, loadDocByPath]
  );

  const handleOpenAdrPaths = useCallback(
    (paths: string[]) => {
      if (paths.length === 0) return;
      setAppMode('portal');
      void loadDocByPath(paths[0], true);
    },
    [loadDocByPath]
  );

  const handleOpenInspectorDoc = useCallback(
    (docPath: string) => {
      setAppMode('portal');
      void loadDocByPath(docPath, true);
    },
    [loadDocByPath]
  );

  const handleSelectionChange = useCallback(
    (selection: { nodeIds: string[]; edgeIds: string[] }) => {
      setSelectedNodeIds(selection.nodeIds);
      setSelectedEdgeIds(selection.edgeIds);
    },
    []
  );

  const handleValidateDsl = useCallback(async () => {
    const client = clientRef.current;
    if (!client) return;
    setValidatingDsl(true);
    try {
      const result = await client.validateDsl(dslRef.current);
      setValidationResult(result);
    } catch (err) {
      setValidationResult({
        valid: false,
        parseError: err instanceof Error ? err.message : String(err),
        workspaceName: workspaceState?.workspaceName ?? '',
        viewCount: 0,
        violationCount: 0,
        violations: []
      });
    } finally {
      setValidatingDsl(false);
    }
  }, [workspaceState?.workspaceName]);

  // Reset multi-selection whenever the active view changes
  useEffect(() => {
    setSelectedNodeIds([]);
    setSelectedEdgeIds([]);
  }, [activeViewKey]);

  // Fetch AI selection context in Studio mode with stale-request cancellation
  useEffect(() => {
    if (appMode !== 'studio' || !inspectorOpen || !activeViewKey) {
      return;
    }
    const client = clientRef.current;
    if (!client) {
      return;
    }
    let cancelled = false;
    setSelectionLoading(true);
    setSelectionError(null);
    const candidateDsl = dslRef.current || undefined;

    client
      .getSelectionContext(activeViewKey, selectedNodeIds, selectedEdgeIds, false, candidateDsl)
      .then((result) => {
        if (cancelled) return;
        setSelectionContext(result);
        setSelectionError(null);
      })
      .catch((err) => {
        if (cancelled) return;
        setSelectionError(err instanceof Error ? err.message : String(err));
      })
      .finally(() => {
        if (!cancelled) {
          setSelectionLoading(false);
        }
      });

    return () => {
      cancelled = true;
    };
  }, [appMode, inspectorOpen, activeViewKey, selectedNodeIds, selectedEdgeIds, workspaceState]);

  const handlePersistLayout = useCallback(
    async (
      viewKey: string,
      positions: Array<{ id: string; x: number; y: number }>,
      edges: Array<{ id: string; vertices: Point[] }>
    ) => {
      const client = clientRef.current;
      if (!client) return;
      try {
        const res = await client.saveLayout(viewKey, positions, edges);
        setLayoutStatus(`Pinned ${res.updatedNodeCount} nodes to workspace.json`);
        window.setTimeout(() => setLayoutStatus(''), 2200);
      } catch (err) {
        setParseError(err instanceof Error ? err.message : String(err));
      }
    },
    []
  );

  const handleResetLayout = useCallback(async (viewKey?: string) => {
    const client = clientRef.current;
    const key = viewKey || activeViewKeyRef.current;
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

  const handleConnectAcp = useCallback(
    async (presetId: string, customCommand?: string, customArgs?: string[]) => {
      const client = clientRef.current;
      if (!client) return;
      setAcpError(null);
      setAcpSessionStatus({
        sessionId: null,
        presetId,
        state: 'connecting',
        detail: `Starting ${presetId}...`
      });
      try {
        const res = await client.startAcpSession(presetId, customCommand, customArgs);
        setAcpSessionStatus({
          sessionId: res.sessionId,
          presetId,
          state: 'connected',
          detail: `Session ${res.sessionId}`
        });
        setAcpMessages((prev) => [
          ...prev,
          {
            id: `sys-${Date.now()}`,
            role: 'system',
            text: `Connected to ACP preset "${presetId}" (${res.sessionId}). Writes will be staged as diffs.`,
            timestamp: Date.now()
          }
        ]);
        const diffs = await client.listDiffs();
        setStagedDiffs(diffs);
      } catch (err) {
        const message = err instanceof Error ? err.message : String(err);
        setAcpError(message);
        setAcpSessionStatus({
          sessionId: null,
          presetId,
          state: 'error',
          detail: message
        });
      }
    },
    []
  );

  const handleDisconnectAcp = useCallback(async () => {
    const client = clientRef.current;
    const currentSessionId = acpSessionStatus.sessionId;
    if (client && currentSessionId && acpSessionStatus.state === 'streaming') {
      try {
        await client.cancelAcpPrompt(currentSessionId);
      } catch {
        // Ignore cancel errors during disconnect
      }
    }
    setAcpSessionStatus({
      sessionId: null,
      presetId: selectedPresetId,
      state: 'disconnected',
      detail: 'Disconnected'
    });
    setAcpMessages((prev) =>
      prev.map((m) => (m.streaming ? { ...m, streaming: false } : m))
    );
  }, [acpSessionStatus.sessionId, acpSessionStatus.state, selectedPresetId]);

  const handleSendAcpPrompt = useCallback(
    async (prompt: string) => {
      const client = clientRef.current;
      const sessionId = acpSessionStatus.sessionId;
      if (!client || !sessionId) return;
      setAcpError(null);
      setAcpMessages((prev) => [
        ...prev,
        {
          id: `user-${Date.now()}`,
          role: 'user',
          text: prompt,
          timestamp: Date.now()
        }
      ]);
      setAcpSessionStatus((prev) => ({
        ...prev,
        state: 'streaming',
        detail: 'Running prompt...'
      }));
      try {
        const res = await client.sendAcpPrompt(sessionId, prompt, {
          viewKey: activeViewKeyRef.current || undefined,
          selectedElementIds: selectedNodeIds,
          selectedEdgeIds
        });
        setAcpSessionStatus((prev) => ({
          ...prev,
          state: 'connected',
          detail: res.stopReason ? `Completed (${res.stopReason})` : 'Ready'
        }));
        setAcpMessages((prev) =>
          prev.map((m) => (m.streaming ? { ...m, streaming: false } : m))
        );
        const diffs = await client.listDiffs();
        setStagedDiffs(diffs);
      } catch (err) {
        const message = err instanceof Error ? err.message : String(err);
        setAcpError(message);
        setAcpSessionStatus((prev) => ({
          ...prev,
          state: 'connected',
          detail: 'Prompt failed'
        }));
        setAcpMessages((prev) =>
          prev.map((m) => (m.streaming ? { ...m, streaming: false } : m))
        );
      }
    },
    [acpSessionStatus.sessionId, selectedEdgeIds, selectedNodeIds]
  );

  const handleCancelAcpPrompt = useCallback(async () => {
    const client = clientRef.current;
    const sessionId = acpSessionStatus.sessionId;
    if (!client || !sessionId) return;
    try {
      await client.cancelAcpPrompt(sessionId);
      setAcpSessionStatus((prev) => ({
        ...prev,
        state: 'connected',
        detail: 'Cancelled'
      }));
      setAcpMessages((prev) =>
        prev.map((m) => (m.streaming ? { ...m, streaming: false } : m))
      );
    } catch (err) {
      setAcpError(err instanceof Error ? err.message : String(err));
    }
  }, [acpSessionStatus.sessionId]);

  const handleApproveDiff = useCallback(
    async (diffId: string) => {
      const client = clientRef.current;
      if (!client) return;
      setDiffActionBusy(true);
      setDiffActionError(null);
      try {
        const res = await client.approveDiff(diffId, activeViewKeyRef.current || undefined);
        const nextStatus = res.status || (res.approved ? 'Approved' : 'Rejected');
        setStagedDiffs((prev) =>
          prev.map((d) => (d.id === diffId ? { ...d, status: nextStatus } : d))
        );
        if (!res.approved) {
          setDiffActionError(res.error ?? res.message ?? 'Diff validation failed');
          return;
        }
        setLayoutStatus(`Approved ${res.targetPath}`);
        window.setTimeout(() => setLayoutStatus(''), 2400);
        if (res.targetPath.toLowerCase().endsWith('.md')) {
          await loadCatalog(false);
          const currentDocPath = activeDocPathRef.current;
          if (currentDocPath && res.targetPath.endsWith(currentDocPath)) {
            if (docDraftRef.current === savedDocRef.current) {
              await loadDocByPath(currentDocPath, false);
            } else {
              setExternalNotice({
                file: res.targetPath,
                timestamp: Date.now()
              });
            }
          }
        } else if (dslRef.current === savedDslRef.current) {
          await loadFromDisk(activeViewKeyRef.current || undefined);
        } else {
          setExternalNotice({
            file: res.targetPath || 'workspace.dsl',
            timestamp: Date.now()
          });
        }
      } catch (err) {
        setDiffActionError(err instanceof Error ? err.message : String(err));
      } finally {
        setDiffActionBusy(false);
      }
    },
    [loadCatalog, loadDocByPath, loadFromDisk]
  );

  const handleRejectDiff = useCallback(async (diffId: string, reason: string) => {
    const client = clientRef.current;
    if (!client) return;
    setDiffActionBusy(true);
    setDiffActionError(null);
    try {
      const res = await client.rejectDiff(diffId, reason);
      setStagedDiffs((prev) =>
        prev.map((d) =>
          d.id === diffId ? { ...d, status: res.status || 'Rejected' } : d
        )
      );
      setLayoutStatus(`Rejected ${res.targetPath}`);
      window.setTimeout(() => setLayoutStatus(''), 2200);
    } catch (err) {
      setDiffActionError(err instanceof Error ? err.message : String(err));
    } finally {
      setDiffActionBusy(false);
    }
  }, []);

  const handleDraftAdrFromDiff = useCallback(
    async (proposal: StagedDiffProposal) => {
      const client = clientRef.current;
      if (!client) return;
      setDiffActionBusy(true);
      setDiffActionError(null);
      try {
        const fileName = proposal.targetPath.split('/').pop() ?? proposal.targetPath;
        const title = `Update ${fileName.replace(/\.[^.]+$/, '')}`;
        const contextSummary = `Proposed architecture change to ${proposal.targetPath} (+${proposal.addedLines}/-${proposal.removedLines} lines) in view ${activeViewKeyRef.current || 'workspace'}.`;
        const decisionSummary = `Adopt the reviewed staged diff for ${proposal.targetPath}.`;
        const consequencesSummary =
          'Architecture model and living documentation remain synchronized under explicit DiffReviewFlow approval.';
        const draft = await client.createAdrDraft(
          title,
          contextSummary,
          decisionSummary,
          consequencesSummary
        );
        setLatestAdrDraft(draft);
        setRightPaneTab('acp');
        setInspectorOpen(true);
        setLayoutStatus(`Drafted ${draft.path}`);
        window.setTimeout(() => setLayoutStatus(''), 2400);
      } catch (err) {
        setDiffActionError(err instanceof Error ? err.message : String(err));
      } finally {
        setDiffActionBusy(false);
      }
    },
    []
  );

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

  const graphs = workspaceState?.graphs ?? [];
  const activeGraph = workspaceState?.activeGraph ?? null;
  const breadcrumbs = activeGraph?.breadcrumbs ?? [];
  const violations = workspaceState?.violations ?? [];

  const adrPathsByElement = useMemo(() => {
    const map = new Map<string, string[]>();
    for (const link of docsCatalog?.elementLinks ?? []) {
      map.set(link.elementKey, link.adrPaths);
      map.set(link.elementKey.toLowerCase(), link.adrPaths);
    }
    return map;
  }, [docsCatalog]);

  const activeViewLinks = useMemo(() => {
    if (!docsCatalog || !activeViewKey) return null;
    return (
      docsCatalog.viewLinks.find(
        (link) => link.viewKey.toLowerCase() === activeViewKey.toLowerCase()
      ) ?? null
    );
  }, [activeViewKey, docsCatalog]);

  const livePreviewDoc: DocDocument | null = useMemo(() => {
    if (!activeDoc) return null;
    return {
      ...activeDoc,
      content: docDraftText
    };
  }, [activeDoc, docDraftText]);

  const activeDiff = useMemo(
    () => stagedDiffs.find((d) => d.id === activeDiffId) ?? null,
    [activeDiffId, stagedDiffs]
  );

  const pendingDiffCount = useMemo(
    () =>
      stagedDiffs.filter((d) => {
        const s = d.status.trim().toLowerCase();
        return s === '' || s === 'pending' || s === 'validated';
      }).length,
    [stagedDiffs]
  );

  const activeSaveHandler =
    appMode === 'studio' && studioTarget === 'doc' ? handleSaveDoc : handleSaveDsl;
  const activeDirty =
    appMode === 'studio' && studioTarget === 'doc' ? isDocDirty : isDslDirty;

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

          <div className="mode-switch" role="tablist" aria-label="Application Mode">
            <button
              type="button"
              role="tab"
              aria-selected={appMode === 'portal'}
              className={`mode-switch-btn ${appMode === 'portal' ? 'is-active' : ''}`}
              onClick={() => setAppMode('portal')}
            >
              Portal
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={appMode === 'studio'}
              className={`mode-switch-btn ${appMode === 'studio' ? 'is-active' : ''}`}
              onClick={() => setAppMode('studio')}
            >
              Studio
            </button>
          </div>

          {appMode === 'studio' && (
            <button
              type="button"
              className="btn"
              onClick={() => setShowSidebarInStudio((prev) => !prev)}
              aria-pressed={showSidebarInStudio}
            >
              {showSidebarInStudio ? 'Hide Tree' : 'Docs Tree'}
            </button>
          )}

          {(appMode === 'studio' || activeTarget.kind === 'view') && breadcrumbs.length > 0 && (
            <>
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
            </>
          )}
        </div>

        <div className="header-right">
          <div className="visual-mode-switch" role="group" aria-label="Diagram Visual Mode">
            <button
              type="button"
              className={`visual-mode-btn ${visualMode === 'c4' ? 'is-active' : ''}`}
              onClick={() => setVisualMode('c4')}
            >
              Strict C4
            </button>
            <button
              type="button"
              className={`visual-mode-btn ${visualMode === 'cloud' ? 'is-active' : ''}`}
              onClick={() => setVisualMode('cloud')}
            >
              Rich Cloud
            </button>
          </div>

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
            onClick={() => setShowInspections((prev) => !prev)}
            title="Toggle Structurizr inspection results"
          >
            Inspections ({violations.length})
          </button>

          {appMode === 'studio' && (
            <button
              type="button"
              className={`btn ${inspectorOpen ? 'btn-active-toggle' : ''}`}
              onClick={() => setInspectorOpen((prev) => !prev)}
              aria-pressed={inspectorOpen}
              title="Toggle AI Context Inspector & ACP Agent Panel"
            >
              AI Studio{pendingDiffCount > 0 ? ` (${pendingDiffCount})` : ''}
            </button>
          )}

          {appMode === 'studio' && (
            <button
              type="button"
              className={`btn ${activeDirty ? 'btn-accent' : 'btn-primary'}`}
              onClick={() => void activeSaveHandler()}
              disabled={saving || !activeDirty}
            >
              {saving
                ? 'Saving...'
                : activeDirty
                  ? studioTarget === 'doc'
                    ? 'Save Doc *'
                    : 'Save DSL *'
                  : 'Saved'}
            </button>
          )}

          <div className="metric-chip" title="Server parse + YAME layout merge latency">
            <span className={`status-dot ${connection}`} />
            <span>{workspaceState ? `${workspaceState.parseTimeMs} ms` : '--'}</span>
          </div>
        </div>
      </header>

      {appMode === 'portal' ? (
        <main className="portal-body">
          <aside className="nav-sidebar">
            <div className="pane-subheader">
              <span className="pane-path">Living Docs & Map</span>
            </div>
            <NavigationTree
              views={workspaceState?.views ?? []}
              catalog={docsCatalog}
              activeTarget={activeTarget}
              onSelectView={(key) => handleSwitchView(key)}
              onSelectDoc={handleSelectDoc}
            />
          </aside>

          <section className="portal-main">
            {externalNotice && (
              <div className="sync-toast" role="status">
                <span>
                  External update detected in <code>{externalNotice.file}</code>
                </span>
                <button
                  type="button"
                  onClick={() => {
                    if (externalNotice.file.toLowerCase().endsWith('.md') && activeDoc) {
                      void loadDocByPath(activeDoc.path, false);
                    } else {
                      void loadFromDisk(activeViewKey || undefined);
                    }
                  }}
                >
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

            {activeTarget.kind === 'doc' && activeDoc ? (
              <div className="portal-doc-scroll">
                <MarkdownLiveViewer
                  doc={activeDoc}
                  catalog={docsCatalog}
                  graphs={graphs}
                  adrPathsByElement={adrPathsByElement}
                  onSelectDoc={handleSelectDoc}
                  onSelectView={(key, mode) => handleOpenViewInStudio(key, mode)}
                  onEditInStudio={(path) => void handleEditDocInStudio(path)}
                />
              </div>
            ) : (
              <div className="portal-view-container">
                <div className="portal-view-bar">
                  <div>
                    <strong>{activeGraph?.title || activeViewKey || 'Architecture View'}</strong>
                    {activeGraph?.description && (
                      <span className="portal-view-desc"> — {activeGraph.description}</span>
                    )}
                  </div>
                  <div className="portal-related-chips">
                    {(activeViewLinks?.docPaths ?? []).map((p) => (
                      <button
                        key={p}
                        type="button"
                        className="adr-cross-link"
                        onClick={() => handleSelectDoc(p)}
                      >
                        Doc: {p.split('/').pop()}
                      </button>
                    ))}
                    {(activeViewLinks?.adrPaths ?? []).map((p) => (
                      <button
                        key={p}
                        type="button"
                        className="adr-cross-link is-highlight"
                        onClick={() => handleSelectDoc(p)}
                      >
                        ADR: {p.split('/').pop()}
                      </button>
                    ))}
                    {activeViewKey && (
                      <button
                        type="button"
                        className="live-embed-studio-btn"
                        onClick={() => handleOpenViewInStudio(activeViewKey, visualMode)}
                      >
                        Edit in Studio ↗
                      </button>
                    )}
                  </div>
                </div>

                <div className="portal-canvas-area">
                  <ReactFlowProvider>
                    <StudioCanvas
                      graph={activeGraph}
                      visualMode={visualMode}
                      readOnly
                      adrPathsByElement={adrPathsByElement}
                      onZoomIn={(nextKey) => handleSwitchView(nextKey)}
                      onOpenAdrs={handleOpenAdrPaths}
                    />
                  </ReactFlowProvider>
                </div>
              </div>
            )}
          </section>
        </main>
      ) : (
        <main className="studio-body">
          {showSidebarInStudio && (
            <aside className="nav-sidebar is-studio">
              <div className="pane-subheader">
                <span className="pane-path">Workspace Tree</span>
              </div>
              <NavigationTree
                views={workspaceState?.views ?? []}
                catalog={docsCatalog}
                activeTarget={
                  studioTarget === 'doc' && activeDoc
                    ? { kind: 'doc', path: activeDoc.path }
                    : { kind: 'view', key: activeViewKey }
                }
                onSelectView={(key) => {
                  setStudioTarget('dsl');
                  handleSwitchView(key);
                }}
                onSelectDoc={(path) => {
                  void handleEditDocInStudio(path);
                }}
              />
            </aside>
          )}

          <section className="editor-pane" style={{ width: `${editorWidthPct}%` }}>
            <div className="pane-subheader">
              <div className="editor-target-group">
                <span className="pane-path">
                  {studioTarget === 'doc' && activeDoc
                    ? activeDoc.path
                    : session?.dslPath ?? 'docs/architecture/workspace.dsl'}
                </span>
                {activeDirty && <span className="dirty-badge">Unsaved · live preview</span>}
              </div>

              <div className="editor-target-actions">
                {activeDoc && (
                  <button
                    type="button"
                    className="mini-switch-btn"
                    onClick={() =>
                      setStudioTarget((prev) => (prev === 'dsl' ? 'doc' : 'dsl'))
                    }
                  >
                    {studioTarget === 'dsl' ? 'Edit Doc' : 'Edit DSL'}
                  </button>
                )}
                <span>{layoutStatus || (studioTarget === 'doc' ? 'Live preview' : '300ms debounce')}</span>
              </div>
            </div>

            <div className="editor-container">
              {studioTarget === 'doc' && activeDoc ? (
                <DslEditor
                  language="markdown"
                  value={docDraftText}
                  onChange={setDocDraftText}
                  onSave={() => void handleSaveDoc()}
                />
              ) : (
                <DslEditor
                  language="structurizr-dsl"
                  value={dslText}
                  onChange={handleDslChange}
                  onSave={() => void handleSaveDsl()}
                />
              )}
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
            {studioTarget === 'doc' && livePreviewDoc ? (
              <>
                <div className="pane-subheader">
                  <span className="pane-path">Live Markdown Preview · {livePreviewDoc.path}</span>
                  <button
                    type="button"
                    className="mini-switch-btn"
                    onClick={() => {
                      setActiveTarget({ kind: 'doc', path: livePreviewDoc.path });
                      setAppMode('portal');
                    }}
                  >
                    Open in Portal ↗
                  </button>
                </div>
                <div className="portal-doc-scroll is-studio-preview">
                  <MarkdownLiveViewer
                    doc={livePreviewDoc}
                    catalog={docsCatalog}
                    graphs={graphs}
                    adrPathsByElement={adrPathsByElement}
                    onSelectDoc={(path) => void handleEditDocInStudio(path)}
                    onSelectView={(key, mode) => handleOpenViewInStudio(key, mode)}
                  />
                </div>
              </>
            ) : (
              <>
                <div className="pane-subheader">
                  <div>
                    <span className="pane-path">
                      {activeGraph ? `${activeGraph.viewType} · ${activeGraph.key}` : 'No view selected'}
                    </span>
                  </div>
                  <div className="view-links-bar">
                    {(activeViewLinks?.adrPaths ?? []).slice(0, 2).map((p) => (
                      <button
                        key={p}
                        type="button"
                        className="node-adr-pill"
                        onClick={() => handleOpenAdrPaths([p])}
                      >
                        ADR: {p.split('/').pop()}
                      </button>
                    ))}
                    <span>
                      {activeGraph
                        ? `${activeGraph.nodes.length} nodes · ${activeGraph.edges.length} edges`
                        : ''}
                    </span>
                  </div>
                </div>

                {externalNotice && (
                  <div className="sync-toast" role="status">
                    <span>
                      External update detected in <code>{externalNotice.file}</code>
                    </span>
                    <button
                      type="button"
                      onClick={() => {
                        if (externalNotice.file.toLowerCase().endsWith('.md') && activeDoc) {
                          void loadDocByPath(activeDoc.path, false);
                        } else {
                          void loadFromDisk(activeViewKey || undefined);
                        }
                      }}
                    >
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

                <ReactFlowProvider>
                  <StudioCanvas
                    graph={activeGraph}
                    visualMode={visualMode}
                    adrPathsByElement={adrPathsByElement}
                    onZoomIn={(nextKey) => handleSwitchView(nextKey)}
                    onOpenAdrs={handleOpenAdrPaths}
                    onSelectionChange={handleSelectionChange}
                    onPersistLayout={(viewKey, pos, edgeList) =>
                      void handlePersistLayout(viewKey, pos, edgeList)
                    }
                    onResetLayout={(key) => void handleResetLayout(key)}
                  />
                </ReactFlowProvider>
              </>
            )}

            {activeDiff && (
              <DiffReviewEditor
                proposal={activeDiff}
                busy={diffActionBusy}
                error={diffActionError}
                onApprove={(diffId) => void handleApproveDiff(diffId)}
                onReject={(diffId, reason) => void handleRejectDiff(diffId, reason)}
                onDraftAdr={(proposal) => void handleDraftAdrFromDiff(proposal)}
                onClose={() => {
                  setActiveDiffId(null);
                  setDiffActionError(null);
                }}
              />
            )}
          </section>

          {inspectorOpen && (
            <aside className="right-panel-shell" aria-label="Studio AI Right Panel">
              <div className="right-panel-tabs" role="tablist" aria-label="Right panel tabs">
                <div className="right-panel-tab-group">
                  <button
                    type="button"
                    role="tab"
                    aria-selected={rightPaneTab === 'inspector'}
                    className={`right-panel-tab ${rightPaneTab === 'inspector' ? 'is-active' : ''}`}
                    onClick={() => setRightPaneTab('inspector')}
                  >
                    Inspector
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={rightPaneTab === 'acp'}
                    className={`right-panel-tab ${rightPaneTab === 'acp' ? 'is-active' : ''}`}
                    onClick={() => setRightPaneTab('acp')}
                  >
                    ACP Agent
                    {pendingDiffCount > 0 && (
                      <span className="right-panel-badge">{pendingDiffCount}</span>
                    )}
                  </button>
                </div>
                <button
                  type="button"
                  className="mini-switch-btn"
                  onClick={() => setInspectorOpen(false)}
                  title="Hide right panel"
                >
                  Hide
                </button>
              </div>

              <div className="right-panel-content">
                {rightPaneTab === 'inspector' ? (
                  <SelectionInspector
                    viewKey={activeViewKey}
                    selectedNodeIds={selectedNodeIds}
                    selectedEdgeIds={selectedEdgeIds}
                    selectionContext={selectionContext}
                    loading={selectionLoading}
                    error={selectionError}
                    validationResult={validationResult}
                    validating={validatingDsl}
                    onValidateDsl={() => void handleValidateDsl()}
                    onOpenDoc={handleOpenInspectorDoc}
                  />
                ) : (
                  <AcpChatPanel
                    presets={acpPresets}
                    selectedPresetId={selectedPresetId}
                    onSelectPreset={setSelectedPresetId}
                    sessionStatus={acpSessionStatus}
                    messages={acpMessages}
                    selectedElementIds={selectedNodeIds}
                    selectedEdgeIds={selectedEdgeIds}
                    activeViewKey={activeViewKey}
                    diffs={stagedDiffs}
                    activeDiffId={activeDiffId}
                    latestAdrDraft={latestAdrDraft}
                    error={acpError}
                    onConnect={(presetId, cmd, args) =>
                      void handleConnectAcp(presetId, cmd, args)
                    }
                    onDisconnect={() => void handleDisconnectAcp()}
                    onSendPrompt={(prompt) => void handleSendAcpPrompt(prompt)}
                    onCancelPrompt={() => void handleCancelAcpPrompt()}
                    onOpenDiff={(diffId) => {
                      setActiveDiffId(diffId);
                      setDiffActionError(null);
                    }}
                    onDismissAdrDraft={() => setLatestAdrDraft(null)}
                  />
                )}
              </div>
            </aside>
          )}
        </main>
      )}
    </div>
  );
}

