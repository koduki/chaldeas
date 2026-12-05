import type {
  AcpAgentPreset,
  AcpCancelResponse,
  AcpPromptResponse,
  AcpSessionStartResponse,
  AdrDraft,
  DiffApprovalResult,
  DiffRejectionResult,
  DocDocument,
  DocsCatalog,
  DslValidationResult,
  ExternalChangeNotification,
  LayoutSaveResult,
  Phase3bWsEvent,
  Point,
  SelectionContextResult,
  SessionInfo,
  StagedDiffProposal,
  WorkspaceLoadResponse,
  WorkspaceState
} from './types';

type PendingCall = {
  resolve: (value: unknown) => void;
  reject: (err: Error) => void;
};

export type ConnectionState = 'connecting' | 'connected' | 'disconnected';

function asRecord(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object' ? (value as Record<string, unknown>) : null;
}

function asString(value: unknown, fallback = ''): string {
  return typeof value === 'string' ? value : fallback;
}

function asNumber(value: unknown, fallback = 0): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

function parseStagedDiffProposal(raw: unknown): StagedDiffProposal | null {
  const obj = asRecord(raw);
  if (!obj) return null;
  const id = asString(obj.id);
  const targetPath = asString(obj.targetPath);
  if (!id || !targetPath) return null;
  return {
    id,
    targetPath,
    targetKind: asString(obj.targetKind, targetPath.toLowerCase().endsWith('.dsl') ? 'dsl' : 'doc'),
    originalContent: asString(obj.originalContent),
    proposedContent: asString(obj.proposedContent),
    unifiedDiff: asString(obj.unifiedDiff),
    addedLines: asNumber(obj.addedLines, 0),
    removedLines: asNumber(obj.removedLines, 0),
    status: asString(obj.status, 'Pending')
  };
}

export class ChaldeasRpcClient {
  private session: SessionInfo | null = null;
  private ws: WebSocket | null = null;
  private nextId = 1;
  private pending = new Map<number, PendingCall>();
  private reconnectTimer: number | null = null;
  private closedManually = false;

  private onConnectionChange: (state: ConnectionState) => void;
  private onExternalChange: (notif: ExternalChangeNotification) => void;
  private onPhase3bEvent?: (event: Phase3bWsEvent) => void;

  constructor(
    onConnectionChange: (state: ConnectionState) => void,
    onExternalChange: (notif: ExternalChangeNotification) => void,
    onPhase3bEvent?: (event: Phase3bWsEvent) => void
  ) {
    this.onConnectionChange = onConnectionChange;
    this.onExternalChange = onExternalChange;
    this.onPhase3bEvent = onPhase3bEvent;
  }

  async connect(): Promise<SessionInfo> {
    this.closedManually = false;
    this.onConnectionChange('connecting');
    const res = await fetch('/api/session', { method: 'GET' });
    if (!res.ok) {
      throw new Error(`Session bootstrap failed (${res.status})`);
    }
    const info = (await res.json()) as SessionInfo;
    this.session = info;
    this.openSocket(info.token);
    return info;
  }

  private openSocket(token: string): void {
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const wsUrl = `${protocol}//${window.location.host}/ws?token=${encodeURIComponent(token)}`;
    const socket = new WebSocket(wsUrl);
    this.ws = socket;

    socket.onopen = () => {
      this.onConnectionChange('connected');
    };

    socket.onmessage = (ev) => {
      try {
        const raw = JSON.parse(String(ev.data)) as Record<string, unknown>;
        const msg = raw as {
          id?: number;
          type?: string;
          method?: string;
          params?: unknown;
          payload?: unknown;
          result?: unknown;
          error?: { code: number; message: string };
        };
        if (typeof msg.id === 'number') {
          const entry = this.pending.get(msg.id);
          if (entry) {
            this.pending.delete(msg.id);
            if (msg.error) {
              entry.reject(new Error(msg.error.message));
            } else {
              entry.resolve(msg.result);
            }
          }
          return;
        }

        if (msg.method === 'workspace/changed' && msg.params) {
          this.onExternalChange(msg.params as ExternalChangeNotification);
          return;
        }

        const eventType = typeof msg.type === 'string' ? msg.type : '';
        if (!eventType) return;

        const payload = asRecord(msg.payload) ?? raw;
        if (eventType === 'workspace_updated' || eventType === 'docs_updated') {
          const file = asString(payload.file) || asString(payload.path) || (eventType === 'docs_updated' ? 'docs/README.md' : 'workspace.dsl');
          this.onExternalChange({
            file,
            timestamp: asNumber(payload.timestamp, Date.now())
          });
          return;
        }

        if (!this.onPhase3bEvent) return;

        if (eventType === 'acp_chunk') {
          this.onPhase3bEvent({
            type: 'acp_chunk',
            sessionId: asString(payload.sessionId) || asString(raw.sessionId) || undefined,
            kind: asString(payload.kind) || asString(raw.kind) || 'text',
            text: asString(payload.text) || asString(raw.text)
          });
        } else if (eventType === 'acp_status') {
          this.onPhase3bEvent({
            type: 'acp_status',
            sessionId: asString(payload.sessionId) || asString(raw.sessionId) || undefined,
            status: asString(payload.status) || asString(raw.status) || 'connected',
            detail: asString(payload.detail) || asString(raw.detail) || undefined
          });
        } else if (eventType === 'diff_proposed') {
          const proposal =
            parseStagedDiffProposal(raw.proposal) ??
            parseStagedDiffProposal(raw.diff) ??
            parseStagedDiffProposal(payload.proposal) ??
            parseStagedDiffProposal(payload.diff) ??
            parseStagedDiffProposal(payload);
          if (proposal) {
            this.onPhase3bEvent({
              type: 'diff_proposed',
              proposal
            });
          }
        } else if (eventType === 'diff_resolved') {
          const diffId =
            asString(payload.id) ||
            asString(payload.diffId) ||
            asString(raw.id) ||
            asString(raw.diffId);
          if (diffId) {
            this.onPhase3bEvent({
              type: 'diff_resolved',
              id: diffId,
              status: asString(payload.status) || asString(raw.status) || 'Resolved',
              targetPath: asString(payload.targetPath) || asString(raw.targetPath) || undefined,
              reason: asString(payload.reason) || asString(raw.reason) || undefined
            });
          }
        }
      } catch {
        // Ignore malformed frames
      }
    };

    socket.onclose = () => {
      this.onConnectionChange('disconnected');
      for (const [, call] of this.pending) {
        call.reject(new Error('WebSocket connection closed'));
      }
      this.pending.clear();
      if (!this.closedManually && this.session) {
        this.reconnectTimer = window.setTimeout(() => {
          if (this.session) {
            this.openSocket(this.session.token);
          }
        }, 1500);
      }
    };

    socket.onerror = () => {
      socket.close();
    };
  }

  disconnect(): void {
    this.closedManually = true;
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.ws) {
      this.ws.close();
      this.ws = null;
    }
  }

  private async callRpc<T>(method: string, params: Record<string, unknown>, restFallback: () => Promise<T>): Promise<T> {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      const id = this.nextId++;
      return new Promise<T>((resolve, reject) => {
        this.pending.set(id, {
          resolve: (v) => resolve(v as T),
          reject
        });
        this.ws!.send(JSON.stringify({ jsonrpc: '2.0', id, method, params }));
      });
    }
    return restFallback();
  }

  private authHeaders(): Record<string, string> {
    return {
      'Content-Type': 'application/json',
      'X-Chaldeas-Token': this.session?.token ?? ''
    };
  }

  private async restJson<T>(url: string, init: RequestInit): Promise<T> {
    const res = await fetch(url, {
      ...init,
      headers: {
        ...this.authHeaders(),
        ...(init.headers as Record<string, string> | undefined)
      }
    });
    const text = await res.text();
    const data = text ? JSON.parse(text) : {};
    if (!res.ok) {
      throw new Error(data.error ?? `Request failed (${res.status})`);
    }
    return data as T;
  }

  loadWorkspace(viewKey?: string): Promise<WorkspaceLoadResponse> {
    const query = viewKey ? `?viewKey=${encodeURIComponent(viewKey)}` : '';
    return this.callRpc<WorkspaceLoadResponse>(
      'workspace/load',
      viewKey ? { viewKey } : {},
      () => this.restJson<WorkspaceLoadResponse>(`/api/workspace${query}`, { method: 'GET' })
    );
  }

  previewDsl(dsl: string, viewKey?: string): Promise<WorkspaceState> {
    const payload = viewKey ? { dsl, viewKey } : { dsl };
    return this.callRpc<WorkspaceState>(
      'dsl/preview',
      payload,
      () => this.restJson<WorkspaceState>('/api/preview', { method: 'POST', body: JSON.stringify(payload) })
    );
  }

  saveDsl(dsl: string, viewKey?: string): Promise<WorkspaceState> {
    const payload = viewKey ? { dsl, viewKey } : { dsl };
    return this.callRpc<WorkspaceState>(
      'dsl/save',
      payload,
      () => this.restJson<WorkspaceState>('/api/dsl', { method: 'PUT', body: JSON.stringify(payload) })
    );
  }

  saveLayout(
    viewKey: string,
    nodes: Array<{ id: string; x: number; y: number }>,
    edges: Array<{ id: string; vertices: Point[] }> = []
  ): Promise<LayoutSaveResult> {
    const payload = { viewKey, nodes, edges };
    return this.callRpc<LayoutSaveResult>(
      'layout/save',
      payload,
      () => this.restJson<LayoutSaveResult>('/api/layout', { method: 'PUT', body: JSON.stringify(payload) })
    );
  }

  resetLayout(viewKey: string): Promise<WorkspaceState> {
    const payload = { viewKey };
    return this.callRpc<WorkspaceState>(
      'layout/reset',
      payload,
      () => this.restJson<WorkspaceState>('/api/layout/reset', { method: 'POST', body: JSON.stringify(payload) })
    );
  }

  loadDocsCatalog(): Promise<DocsCatalog> {
    return this.callRpc<DocsCatalog>(
      'docs/catalog',
      {},
      () => this.restJson<DocsCatalog>('/api/docs', { method: 'GET' })
    );
  }

  loadDoc(path: string): Promise<DocDocument> {
    return this.callRpc<DocDocument>(
      'docs/load',
      { path },
      () => this.restJson<DocDocument>(`/api/docs/content?path=${encodeURIComponent(path)}`, { method: 'GET' })
    );
  }

  saveDoc(path: string, content: string): Promise<DocDocument> {
    const payload = { path, content };
    return this.callRpc<DocDocument>(
      'docs/save',
      payload,
      () => this.restJson<DocDocument>('/api/docs/content', { method: 'PUT', body: JSON.stringify(payload) })
    );
  }

  validateDsl(dsl: string): Promise<DslValidationResult> {
    const payload = { dsl };
    return this.callRpc<DslValidationResult>(
      'dsl/validate',
      payload,
      () => this.restJson<DslValidationResult>('/api/validate', { method: 'POST', body: JSON.stringify(payload) })
    );
  }

  getSelectionContext(
    viewKey: string,
    nodeIds: string[],
    edgeIds: string[],
    includeAdrContent = false,
    dsl?: string
  ): Promise<SelectionContextResult> {
    const payload: Record<string, unknown> = {
      viewKey,
      nodeIds,
      edgeIds,
      includeAdrContent
    };
    if (dsl !== undefined) {
      payload.dsl = dsl;
    }
    return this.callRpc<SelectionContextResult>(
      'selection/context',
      payload,
      () =>
        this.restJson<SelectionContextResult>('/api/selection/context', {
          method: 'POST',
          body: JSON.stringify(payload)
        })
    );
  }

  // Phase 3b: ACP Agent, Diff Review & ADR Draft REST helpers (authenticated via X-Chaldeas-Token)

  async getAcpAgents(): Promise<AcpAgentPreset[]> {
    const data = await this.restJson<
      AcpAgentPreset[] | { agents?: AcpAgentPreset[]; presets?: AcpAgentPreset[] }
    >('/api/acp/agents', { method: 'GET' });
    if (Array.isArray(data)) return data;
    return data.agents ?? data.presets ?? [];
  }

  startAcpSession(
    presetId: string,
    command?: string,
    args?: string[]
  ): Promise<AcpSessionStartResponse> {
    const payload: Record<string, unknown> = { presetId };
    if (command && command.trim().length > 0) {
      payload.command = command.trim();
    }
    if (args && args.length > 0) {
      payload.args = args;
    }
    return this.restJson<AcpSessionStartResponse>('/api/acp/session', {
      method: 'POST',
      body: JSON.stringify(payload)
    });
  }

  sendAcpPrompt(
    sessionId: string,
    prompt: string,
    context?: {
      viewKey?: string;
      selectedElementIds?: string[];
      selectedEdgeIds?: string[];
    }
  ): Promise<AcpPromptResponse> {
    const payload: Record<string, unknown> = { sessionId, prompt };
    if (context?.viewKey) {
      payload.viewKey = context.viewKey;
    }
    if (context?.selectedElementIds && context.selectedElementIds.length > 0) {
      payload.selectedElementIds = context.selectedElementIds;
    }
    if (context?.selectedEdgeIds && context.selectedEdgeIds.length > 0) {
      payload.selectedEdgeIds = context.selectedEdgeIds;
    }
    return this.restJson<AcpPromptResponse>('/api/acp/prompt', {
      method: 'POST',
      body: JSON.stringify(payload)
    });
  }

  cancelAcpPrompt(sessionId: string): Promise<AcpCancelResponse> {
    return this.restJson<AcpCancelResponse>('/api/acp/cancel', {
      method: 'POST',
      body: JSON.stringify({ sessionId })
    });
  }

  async listDiffs(): Promise<StagedDiffProposal[]> {
    const data = await this.restJson<
      StagedDiffProposal[] | { diffs?: StagedDiffProposal[]; items?: StagedDiffProposal[] }
    >('/api/diffs', { method: 'GET' });
    if (Array.isArray(data)) return data;
    return data.diffs ?? data.items ?? [];
  }

  approveDiff(diffId: string, viewKey?: string): Promise<DiffApprovalResult> {
    const payload: Record<string, unknown> = {};
    if (viewKey) {
      payload.viewKey = viewKey;
    }
    return this.restJson<DiffApprovalResult>(
      `/api/diffs/${encodeURIComponent(diffId)}/approve`,
      {
        method: 'POST',
        body: JSON.stringify(payload)
      }
    );
  }

  rejectDiff(diffId: string, reason = ''): Promise<DiffRejectionResult> {
    return this.restJson<DiffRejectionResult>(
      `/api/diffs/${encodeURIComponent(diffId)}/reject`,
      {
        method: 'POST',
        body: JSON.stringify({ reason })
      }
    );
  }

  createAdrDraft(
    title: string,
    contextSummary: string,
    decisionSummary: string,
    consequencesSummary: string
  ): Promise<AdrDraft> {
    return this.restJson<AdrDraft>('/api/adr/draft', {
      method: 'POST',
      body: JSON.stringify({
        title,
        contextSummary,
        decisionSummary,
        consequencesSummary
      })
    });
  }
}

