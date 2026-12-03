export interface Point {
  x: number;
  y: number;
}

export interface GraphNode {
  id: string;
  name: string;
  kind: string;
  description: string;
  technology: string;
  tags: string[];
  parentId: string | null;
  drilldownViewKey: string | null;
  x: number;
  y: number;
  manualLayout: boolean;
}

export interface GraphEdge {
  id: string;
  source: string;
  target: string;
  label: string;
  technology: string;
  vertices: Point[];
}

export interface BreadcrumbItem {
  viewKey: string;
  label: string;
}

export interface GraphView {
  key: string;
  viewType: string;
  title: string;
  description: string;
  breadcrumbs: BreadcrumbItem[];
  nodes: GraphNode[];
  edges: GraphEdge[];
}

export interface ViewSummary {
  key: string;
  viewType: string;
  title: string;
  parentViewKey: string | null;
  nodeCount: number;
  edgeCount: number;
}

export interface InspectionViolation {
  severity: string;
  type: string;
  message: string;
}

export interface WorkspaceState {
  workspaceName: string;
  workspaceDescription: string;
  activeViewKey: string;
  views: ViewSummary[];
  activeGraph: GraphView | null;
  violations: InspectionViolation[];
  parseTimeMs: number;
}

export interface WorkspaceLoadResponse {
  dsl: string;
  state: WorkspaceState;
}

export interface LayoutSaveResult {
  saved: boolean;
  viewKey: string;
  updatedNodeCount: number;
  workspaceJsonLength: number;
}

export interface SessionInfo {
  token: string;
  repoName: string;
  dslPath: string;
  jsonPath: string;
}

export interface ExternalChangeNotification {
  file: string;
  timestamp: number;
}
