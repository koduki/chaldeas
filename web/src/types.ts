export interface Point {
  x: number;
  y: number;
}

export interface GraphNode {
  id: string;
  canonicalName: string;
  modelElementId: string;
  name: string;
  kind: string;
  description: string;
  technology: string;
  tags: string[];
  instances: string;
  isGroup: boolean;
  iconUrl: string;
  shape: string;
  background: string;
  color: string;
  stroke: string;
  borderStyle: string;
  parentId: string | null;
  drilldownViewKey: string | null;
  x: number;
  y: number;
  width: number;
  height: number;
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
  graphs: GraphView[];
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

export interface EmbeddedViewRef {
  viewKey: string;
  theme: string;
}

export interface AdrMetadata {
  adrId: string;
  status: string;
  date: string;
  supersedes: string[];
  supersededBy: string[];
  relatedViews: string[];
  relatedElements: string[];
}

export interface DocSummary {
  path: string;
  title: string;
  category: string;
  adr: AdrMetadata | null;
  embeddedViews: string[];
  lastModifiedMs: number;
}

export interface DocDocument {
  path: string;
  title: string;
  category: string;
  content: string;
  adr: AdrMetadata | null;
  embeddedViews: EmbeddedViewRef[];
  lastModifiedMs: number;
}

export interface ViewDocLink {
  viewKey: string;
  docPaths: string[];
  adrPaths: string[];
}

export interface ElementAdrLink {
  elementKey: string;
  adrPaths: string[];
}

export interface DocsCatalog {
  specs: DocSummary[];
  adrs: DocSummary[];
  overviewDocs: DocSummary[];
  viewLinks: ViewDocLink[];
  elementLinks: ElementAdrLink[];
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

export interface DslValidationResult {
  valid: boolean;
  parseError: string | null;
  workspaceName: string;
  viewCount: number;
  violationCount: number;
  violations: InspectionViolation[];
}

export interface InspectionSummaryCounts {
  total: number;
  error: number;
  warning: number;
  info: number;
}

export interface WorkspaceInspectionResult {
  valid: boolean;
  parseError: string | null;
  workspaceName: string;
  summary: InspectionSummaryCounts;
  violations: InspectionViolation[];
}

export interface SelectedNodeContext {
  id: string;
  modelElementId: string;
  canonicalName: string;
  name: string;
  kind: string;
  description: string;
  technology: string;
  tags: string[];
  parentId: string | null;
  drilldownViewKey: string | null;
}

export interface SelectedEdgeContext {
  id: string;
  sourceId: string;
  sourceName: string;
  targetId: string;
  targetName: string;
  description: string;
  technology: string;
}

export interface NeighborRelation {
  direction: string;
  edgeId: string;
  peerNodeId: string;
  peerName: string;
  peerKind: string;
  anchorNodeId: string;
  anchorName: string;
  description: string;
  technology: string;
}

export interface DslExcerpt {
  startLine: number;
  endLine: number;
  matchedTarget: string;
  content: string;
}

export interface LinkedDocContext {
  path: string;
  title: string;
  category: string;
  adrStatus: string | null;
  matchReason: string;
  content: string | null;
}

export interface SelectionContextResult {
  workspaceName: string;
  viewKey: string;
  viewTitle: string;
  viewType: string;
  selectedNodes: SelectedNodeContext[];
  selectedEdges: SelectedEdgeContext[];
  incomingRelations: NeighborRelation[];
  outgoingRelations: NeighborRelation[];
  dslExcerpts: DslExcerpt[];
  linkedDocs: LinkedDocContext[];
  violations: InspectionViolation[];
  promptSummary: string;
}

export type AppMode = 'portal' | 'studio';
export type VisualMode = 'c4' | 'cloud';
