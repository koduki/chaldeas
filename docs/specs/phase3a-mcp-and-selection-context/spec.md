# Feature Contract: Chaldeas Phase 3a — Structurizr MCP STDIO Server, YAME `Untrusted`/`Validated` Selection Context & Validation API, and Web Studio Right-Pane Inspector

- **Slug**: `phase3a-mcp-and-selection-context`
- **PR / Branch**: `feat/phase3a-mcp-and-selection-context`
- **Delivery Target**: `merge-only`
- **Protected Path Unlocks (`allowedProtectedPaths`)**: `[]` (none)
- **Normative References**:
  - `README.md`
  - `docs/requirements.md` (§2, §3.1 D, §4.1, §6 Phase 3)
  - `docs/specs/phase1-design.md`
  - `docs/specs/phase2-design.md`
  - `.agents/rules/jvm-yame-and-adapters.md`
  - `.agents/rules/server-security-and-web.md`
  - `.agents/rules/specs-docs-and-ci.md`

---

## 1. Goals & Non-Goals

### Goals (Phase 3a)
1. **`:host-adapters` (Java 25 — Official MCP Java SDK STDIO Adapter)**:
   - Pin `mcpSdkVersion=2.1.0` in `gradle.properties`.
   - In `host-adapters/build.gradle.kts`, add `implementation(platform("io.modelcontextprotocol.sdk:mcp-bom:$mcpSdkVersion"))`, `implementation("io.modelcontextprotocol.sdk:mcp-core")`, and `implementation("io.modelcontextprotocol.sdk:mcp-json-jackson2")` (**NEVER** add `io.modelcontextprotocol.sdk:mcp` or `mcp-json-jackson3`, preserving Jackson 2.x compatibility with `structurizr-client` and `javalin`).
   - Add `chaldeas.adapters.McpToolExecutor` callback interface (keeping `:host-adapters` strictly decoupled from `:core` and `:server`):
     - `public record ToolCallOutcome(boolean ok, String payloadOrError) {}`
     - Methods: `validateDsl(String dsl)`, `inspectWorkspace(Optional<String> candidateDsl)`, `getWorkspaceSummary()`, `getSelectionContext(String viewKey, List<String> nodeIds, List<String> edgeIds, boolean includeAdrContent)`, `listDocs()`, `readDoc(String path)`, `saveDsl(String dsl, Optional<String> viewKey)`, `saveDoc(String path, String content)`.
   - Add `chaldeas.adapters.McpServerAdapter` (`implements AutoCloseable`):
     - Factory methods `startStdio(McpToolExecutor executor, InputStream in, OutputStream out)` and `startStdio(McpToolExecutor executor)`.
     - Uses `McpServer.sync(new StdioServerTransportProvider(jsonMapper, in, out))` with explicit `new JacksonMcpJsonMapper(MAPPER)` and `new DefaultJsonSchemaValidator(MAPPER)` (zero ServiceLoader fragility in `fatJar`), `ServerCapabilities.builder().tools(false).build()`, `Implementation("chaldeas", "0.1.0")`, and zero `System.out.*` calls.
     - Registers exactly **8 tools** with strict JSON Schemas (`additionalProperties: false`), returning `isError: false` + `TextContent(jsonString)` + `structuredContent` on success and `isError: true` + `TextContent("{\"error\":\"...\"}")` on error:
       1. `validate_dsl` (`{ dsl: string }`, required `["dsl"]`): validates candidate DSL in-memory without writing to disk; returns `isError: false` with `DslValidationResult` (`valid: false, parseError: "..."` on syntax error).
       2. `inspect_workspace` (`{ dsl?: string }`, required `[]`): runs Structurizr Inspection on repo `workspace.dsl` (or optional candidate `dsl`) without writing to disk; returns `WorkspaceInspectionResult` with severity summary counts.
       3. `get_workspace_summary` (`{}`, required `[]`): returns `WorkspaceSummaryResult` (workspace name/description, view summaries, `viewLinks`, `elementLinks`, `violationSummary`).
       4. `get_selection_context` (`{ viewKey: string, nodeIds?: string[], edgeIds?: string[], includeAdrContent?: boolean }`, required `["viewKey"]`): returns `SelectionContextResult` (selected nodes/edges, incoming/outgoing neighbor relations, 1-based bounded `workspace.dsl` excerpts, linked ADRs/specs via `elementLinks` & `viewLinks`, relevant violations, deterministic `promptSummary`). Unknown/blank `viewKey` returns `isError: true`.
       5. `list_docs` (`{}`, required `[]`): returns `DocsCatalog`.
       6. `read_doc` (`{ path: string }`, required `["path"]`): reads confined `docs/**/*.md` (`DocDocument`); path traversal, symlink escape, non-`docs/**/*.md`, or missing file returns `isError: true`.
       7. `save_dsl` (`{ dsl: string, viewKey?: string }`, required `["dsl"]`): validates candidate DSL via `:core` (`Untrusted<String>` -> `Validated<String>`) BEFORE writing `docs/architecture/workspace.dsl`. Rejects empty/invalid DSL with `isError: true` leaving `workspace.dsl` untouched. **NEVER mutates `workspace.json`** (Models-as-Code vs Layout separation invariant).
       8. `save_doc` (`{ path: string, content: string }`, required `["path", "content"]`): validates `path` (`docs/**/*.md`, confined via `ConfinedFileBridge.resolveConfined`) and `content` (non-blank, zero `\u0000`) via `:core` (`Untrusted<String>` -> `Validated<String>`) BEFORE writing. Invalid path/content returns `isError: true` without writing.

2. **`:core` (YAME v0.3, `--target=java25`, pure `effects()` + `Untrusted<String>` / `Validated<String>` IFC boundary)**:
   - Keep `core/src/main/yame/chaldeas/core/bridge/HostBridge.yame` as the SOLE `@java_adapter` I/O boundary (zero `java.io.`, `java.nio.file.`, `java.net.`, `io.javalin.` outside `HostBridge.yame`).
   - Add plain `@derive(JsonCodec)` DTOs in `core/src/main/yame/chaldeas/core/model/Model.yame` (zero `Untrusted`/`Validated` fields inside `@derive(JsonCodec)` per `YAME-SCHEMA-001`):
     - `DslValidationResult(valid: Bool, parseError: Option<String>, workspaceName: String, viewCount: Int, violationCount: Int, violations: List<InspectionViolation>)`
     - `InspectionSummaryCounts(total: Int, error: Int, warning: Int, info: Int)`
     - `WorkspaceInspectionResult(valid: Bool, parseError: Option<String>, workspaceName: String, summary: InspectionSummaryCounts, violations: List<InspectionViolation>)`
     - `WorkspaceSummaryResult(workspaceName: String, workspaceDescription: String, views: List<ViewSummary>, viewLinks: List<ViewDocLink>, elementLinks: List<ElementAdrLink>, violationSummary: InspectionSummaryCounts)`
     - `SelectionContextRequest(viewKey: String, nodeIds: List<String>, edgeIds: List<String>, includeAdrContent: Option<Bool>)`
     - `SelectedNodeContext(id: String, modelElementId: String, canonicalName: String, name: String, kind: String, description: String, technology: String, tags: List<String>, parentId: Option<String>, drilldownViewKey: Option<String>)`
     - `SelectedEdgeContext(id: String, sourceId: String, sourceName: String, targetId: String, targetName: String, description: String, technology: String)`
     - `NeighborRelation(direction: String, edgeId: String, peerNodeId: String, peerName: String, peerKind: String, anchorNodeId: String, anchorName: String, description: String, technology: String)`
     - `DslExcerpt(startLine: Int, endLine: Int, matchedTarget: String, content: String)`
     - `LinkedDocContext(path: String, title: String, category: String, adrStatus: Option<String>, matchReason: String, content: Option<String>)`
     - `SelectionContextResult(workspaceName: String, viewKey: String, viewTitle: String, viewType: String, selectedNodes: List<SelectedNodeContext>, selectedEdges: List<SelectedEdgeContext>, incomingRelations: List<NeighborRelation>, outgoingRelations: List<NeighborRelation>, dslExcerpts: List<DslExcerpt>, linkedDocs: List<LinkedDocContext>, violations: List<InspectionViolation>, promptSummary: String)`
   - Add pure `effects()` module `core/src/main/yame/chaldeas/core/context/ContextEngine.yame`:
     - `summarizeViolations`, `buildWorkspaceSummary`, `buildSelectionContext`.
     - Deterministic 1-based line-range DSL excerpt extraction tracking brace depth and short + hierarchical DSL identifiers (e.g., `ngjCore` and `chaldeas.ngjCore` so `Related Elements: chaldeas.ngjCore` ADR links match accurately), expanding blocks up to 30 lines and bounding merged output (`<= 120` lines / `<= 4000` chars).
     - Deterministic incoming/outgoing neighbor extraction, deduplicated bidirectional ADR/spec resolution (`includeAdrContent` toggle), relevant violation filtering, and Markdown `promptSummary` generation.
   - Extend `core/src/main/yame/chaldeas/core/service/WorkspaceService.yame`:
     - Boundary validation gates using real YAME v0.3 `Untrusted<String>` -> `Result<Validated<String>, ValidationError>`:
       - `validateDslSyntax(dslAbsPath: String, existingJson: Option<String>, rawDsl: Untrusted<String>, requestedViewKey: Option<String>) -> Result<Validated<String>, ValidationError> effects(FsRead, Clock)`
       - `validateDocPath(rawPath: Untrusted<String>) -> Result<Validated<String>, ValidationError> effects()`
       - `validateDocContent(rawContent: Untrusted<String>) -> Result<Validated<String>, ValidationError> effects()`
     - Boundary write services proving Selective PC-Guard safety (matching `Result<Validated<String>, ValidationError>` and unwrapping `.value()` before `FsWrite`):
       - `saveUntrustedDsl(repoRoot: String, dslRelPath: String, jsonRelPath: String, dslAbsPath: String, rawDsl: Untrusted<String>, requestedViewKey: Option<String>) -> Result<String, String> effects(FsRead, FsWrite, Clock)` (**NEVER** writes `jsonRelPath`)
       - `saveUntrustedDoc(repoRoot: String, rawPath: Untrusted<String>, rawContent: Untrusted<String>) -> Result<String, String> effects(FsRead, FsWrite, Clock)`
       - Existing `saveDslAndPreview` and `saveDoc` remain backwards-compatible by delegating through `Untrusted(...)`.
     - Read/Validate/Context services:
       - `validateDsl(repoRoot: String, jsonRelPath: String, dslAbsPath: String, rawDsl: Untrusted<String>) -> Result<String, String> effects(FsRead, Clock)`
       - `inspectWorkspace(repoRoot: String, dslRelPath: String, jsonRelPath: String, dslAbsPath: String, candidateDsl: Option<Untrusted<String>>) -> Result<String, String> effects(FsRead, Clock)`
       - `getWorkspaceSummary(repoRoot: String, dslRelPath: String, jsonRelPath: String, dslAbsPath: String) -> Result<String, String> effects(FsRead, Clock)`
       - `getSelectionContext(repoRoot: String, dslRelPath: String, jsonRelPath: String, dslAbsPath: String, requestJson: String, candidateDsl: Option<Untrusted<String>>) -> Result<String, String> effects(FsRead)`

3. **`:server` (Java 25 / Javalin + `--mcp-stdio` CLI + `fatJar`)**:
   - In `server/build.gradle.kts`, add `implementation("dev.yame:yame-runtime:$yameVersion")` and merge `META-INF/services/*` deterministically in `fatJar` while keeping `mainClass = "chaldeas.server.ChaldeasServer"` and excluding `META-INF/*.SF|DSA|RSA`.
   - Add `server/src/main/resources/simplelogger.properties` routing SLF4J Simple strictly to `System.err` (`org.slf4j.simpleLogger.logFile=System.err`, `defaultLogLevel=warn`, `showDateTime=false`).
   - Update `NgjCoreInvoker`: enforce `ConfinedFileBridge.resolveConfined` on `dslRelPath` / `jsonRelPath`, wrap external strings with `yame.runtime.UntrustedValue.of(...)`, and expose `validateDsl`, `inspectWorkspace`, `getWorkspaceSummary`, `getSelectionContext`.
   - Update `ChaldeasServer`:
     - CLI flags: `--repo`, `--dsl`, `--json`, `--mcp-stdio` (plus existing flags).
     - `--mcp-stdio` mode: set `org.slf4j.simpleLogger.logFile=System.err`, capture `PrintStream mcpStdout = System.out`, redirect `System.setOut(System.err)`, start `McpServerAdapter.startStdio(executor, System.in, mcpStdout)` WITHOUT starting Javalin, WITHOUT binding HTTP ports, WITHOUT starting `WorkspaceFileWatcher`, and emitting zero non-JSON-RPC bytes to `stdout`.
     - HTTP/WS endpoints (all protected by existing `LocalSecurityGuard` `isHostAllowed`, `isOriginAllowed`, `MessageDigest.isEqual` token check):
       - `POST /api/validate` & WS JSON-RPC `dsl/validate` (`{ dsl }` -> `DslValidationResult`)
       - `POST /api/selection/context` & WS JSON-RPC `selection/context` (`{ viewKey, nodeIds?, edgeIds?, includeAdrContent?, dsl? }` -> `SelectionContextResult`)

4. **`web/` (React 19 + TypeScript + Vite — Right-Pane Selection Context & Validation Inspector)**:
   - Update `web/src/types.ts` and `web/src/rpcClient.ts` (`validateDsl`, `getSelectionContext`).
   - Lift multi-selection (`selectedNodeIds`, `selectedEdgeIds`) from `StudioCanvas.tsx` (`onSelectionChange` guarded with a sorted-ID `useRef` to prevent render/RPC loops) to `App.tsx`.
   - Add collapsible right-hand `web/src/components/SelectionInspector.tsx` (**strictly zero** `dangerouslySetInnerHTML`, `.innerHTML`, `.outerHTML`, `insertAdjacentHTML`, `document.write`) displaying selected elements/edges, neighbor relations, 1-based DSL excerpts, clickable linked ADRs/specs, live Validate DSL trigger & violation list, and one-click **"Copy AI Context (Prompt)"** & **"Copy AI Context (JSON)"** actions.

### Non-Goals (Deferred to Phase 3b / 3c)
- HTTP/SSE MCP server transport (Phase 3a is STDIO-only).
- ACP client chat panel, Unified Diff approval workflow, automatic ADR draft generation (Phase 3b).
- GUI element/relationship creation AST reverse-reflection into `workspace.dsl` (Phase 3c).
- Legacy `NGJ` class/file renames (`NgjCoreInvoker`, `WorkspaceServiceNgjTest`).

---

## 2. Ownership Plan (Disjoint Waves)
- **Wave 1 (3 Parallel Workers, Strictly Disjoint `owned_files`)**:
  - `W1-A :host-adapters` (`complex`): `gradle.properties`, `host-adapters/build.gradle.kts`, `host-adapters/src/main/java/chaldeas/adapters/McpToolExecutor.java`, `host-adapters/src/main/java/chaldeas/adapters/McpServerAdapter.java`, `host-adapters/src/test/java/chaldeas/adapters/McpServerAdapterTest.java`
  - `W1-B :core` (`complex`): `core/src/main/yame/chaldeas/core/model/Model.yame`, `core/src/main/yame/chaldeas/core/context/ContextEngine.yame`, `core/src/main/yame/chaldeas/core/service/WorkspaceService.yame`, `core/src/test/java/chaldeas/core/ContextEngineTest.java`
  - `W1-C web/` (`complex`): `web/src/types.ts`, `web/src/rpcClient.ts`, `web/src/components/StudioCanvas.tsx`, `web/src/components/SelectionInspector.tsx`, `web/src/App.tsx`, `web/src/styles/index.css`
- **Wave 2 (Sequential Integration, after `W1-A` & `W1-B`)**:
  - `W2-A :server` (`complex`): `server/build.gradle.kts`, `server/src/main/resources/simplelogger.properties`, `server/src/main/java/chaldeas/server/NgjCoreInvoker.java`, `server/src/main/java/chaldeas/server/ChaldeasServer.java`, `server/src/test/java/chaldeas/server/ChaldeasServerIntegrationTest.java`

---

## 3. Clean-Room Oracle Test Plan (`S3a`)
- `core/src/test/java/chaldeas/oracle/Phase3aContextCoreOracleTest.java` (`AC-1`, `AC-2`)
- `server/src/test/java/chaldeas/oracle/Phase3aMcpServerOracleTest.java` (`AC-3`, `AC-4`, `AC-5`, `AC-6`)
- `tests/oracle/phase3a-mcp-context.oracle.test.cjs` (`AC-7`, `AC-8`)
