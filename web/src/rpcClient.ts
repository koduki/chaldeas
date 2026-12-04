import type {
  DocDocument,
  DocsCatalog,
  DslValidationResult,
  ExternalChangeNotification,
  LayoutSaveResult,
  Point,
  SelectionContextResult,
  SessionInfo,
  WorkspaceLoadResponse,
  WorkspaceState
} from './types';

type PendingCall = {
  resolve: (value: unknown) => void;
  reject: (err: Error) => void;
};

export type ConnectionState = 'connecting' | 'connected' | 'disconnected';

export class ChaldeasRpcClient {
  private session: SessionInfo | null = null;
  private ws: WebSocket | null = null;
  private nextId = 1;
  private pending = new Map<number, PendingCall>();
  private reconnectTimer: number | null = null;
  private closedManually = false;

  private onConnectionChange: (state: ConnectionState) => void;
  private onExternalChange: (notif: ExternalChangeNotification) => void;

  constructor(
    onConnectionChange: (state: ConnectionState) => void,
    onExternalChange: (notif: ExternalChangeNotification) => void
  ) {
    this.onConnectionChange = onConnectionChange;
    this.onExternalChange = onExternalChange;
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
        const msg = JSON.parse(String(ev.data)) as {
          id?: number;
          method?: string;
          params?: unknown;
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
        } else if (msg.method === 'workspace/changed' && msg.params) {
          this.onExternalChange(msg.params as ExternalChangeNotification);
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
}
