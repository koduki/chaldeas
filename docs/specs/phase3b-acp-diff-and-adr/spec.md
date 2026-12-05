# Phase 3b Specification — ACP Agent Integration, Diff Review Protocol & ADR Draft Engine

## 1. Goal & Scope
Deliver Chaldeas Phase 3b in a single cohesive PR (`merge-only`, `<= 3000` prod LOC):
- Official ACP Java SDK (`com.agentclientprotocol:acp-core:0.83.0` + `com.agentclientprotocol:acp-json-jackson2:0.83.0`) integration in `:host-adapters` with safe staging (`terminal = false`, confined reads, intercepted writes -> Unified Diff queue).
- YAME `:core` `@must_resolve public protocol DiffReviewFlow`, `Untrusted<T>`/`Validated<T>` diff approval/rejection APIs, and deterministic ADR draft engine (`docs/adr/NNNN-<slug>.md`, `Status: Proposed`).
- Thread-safe `:server` `AcpSessionManager`, per-session WS send locking (`wsSendLocks`), and `LocalSecurityGuard`-protected HTTP/WS routes.
- `web/` Monaco `DiffEditor` (`DiffReviewEditor.tsx`) and right-pane tabbed `AcpChatPanel.tsx` with zero raw HTML sinks.

## 2. Normative Requirements & Acceptance Criteria

### AC-1 (`CORE-DIFF-PROTOCOL-01`): YAME `:core` `DiffReviewFlow` Protocol & Diff Approval/Rejection
- Package `chaldeas.core.review` (`core/src/main/yame/chaldeas/core/review/ReviewEngine.yame`):
  - Defines `@must_resolve public protocol DiffReviewFlow` with:
    - `initial Pending;`
    - `states Validated;`
    - `final Approved, Rejected;`
    - `transition validate(Pending) -> Validated effects();`
    - `transition approve(Validated) -> Approved effects(FsWrite);`
    - `transition reject(Pending) -> Rejected effects();`
    - `transition reject(Validated) -> Rejected effects();`
  - Pure deterministic `buildDiffSummary(targetPath: String, originalContent: String, proposedContent: String) -> DiffSummary effects()` computing unified diff text, added/removed line counts, and `hasChanges`.
- Package `chaldeas.core.model` (`Model.yame`):
  - Adds `@derive(JsonCodec)` records: `DiffSummary`, `AdrDraft`, `DiffApprovalResult`, `DiffRejectionResult` (containing NO `ProtocolToken`/`Untrusted`/`Validated` fields per `YAME-SCHEMA-001`).
- Package `chaldeas.core.service` (`WorkspaceService.yame`):
  - `previewDiff(targetPath: String, originalContent: String, proposedContent: String) -> Result<String, String> effects()`
  - `approveDslDiff(repoRoot: String, dslRelPath: String, jsonRelPath: String, rawProposedDsl: Untrusted<String>, requestedViewKey: Option<String>) -> Result<String, String> effects(FsRead, FsWrite, Clock)` — runs `DiffReviewFlow` (`Pending -> Validated -> Approved`), validates DSL syntax via `validateDslSyntax`, writes **ONLY** `workspace.dsl` (NEVER mutates `workspace.json`), returns JSON `DiffApprovalResult`; on invalid DSL transitions to `Rejected` and leaves disk untouched.
  - `approveDocDiff(repoRoot: String, rawDocRelPath: Untrusted<String>, rawProposedContent: Untrusted<String>) -> Result<String, String> effects(FsRead, FsWrite)` — runs `DiffReviewFlow`, validates path (`docs/*.md`, no `..`, no NUL) and non-blank content, writes only the confined doc file; on invalid path/content rejects without writing disk.
  - `rejectDiff(targetPath: String, reason: String) -> Result<String, String> effects()` — runs `DiffReviewFlow` (`Pending -> Rejected`) and returns JSON `DiffRejectionResult` without touching disk.
- `:core` must NEVER import `java.io`, `java.nio.file`, `java.net`, or `io.javalin` outside `HostBridge.yame`.

### AC-2 (`CORE-ADR-DRAFT-01`): Deterministic ADR Draft Engine
- `ReviewEngine.yame` + `WorkspaceService.createAdrDraft(repoRoot: String, rawTitle: Untrusted<String>, contextSummary: String, decisionSummary: String, consequencesSummary: String) -> Result<String, String> effects(FsRead)`:
  - Scans existing `docs/adr/*.md` files (via `listMarkdownDocsJson`), computes next sequential 4-digit ADR number (`0001`, `0002`, ..., `max + 1`).
  - Normalizes title into a deterministic lowercase ASCII kebab-case slug (`[a-z0-9-]`, fallback `architecture-decision`).
  - Produces `AdrDraft` JSON with `path` (`docs/adr/NNNN-<slug>.md`), `number`, `title`, `status = "Proposed"`, and MADR-style Markdown `content` containing `# NNNN. <Title>`, `## Status\n\nProposed`, `## Context`, `## Decision`, and `## Consequences`.
  - Pure draft generation does NOT overwrite existing ADR files on disk; persisting an ADR draft uses `approveDocDiff` (confined to `docs/*.md`).

### AC-3 (`ACP-SDK-CONFINEMENT-01`): Official ACP Java SDK Adapter & Safe Staging
- `gradle.properties` defines `acpSdkVersion=0.83.0`.
- `host-adapters/build.gradle.kts` aligns Jackson via `implementation(enforcedPlatform("com.fasterxml.jackson:jackson-bom:$jacksonVersion"))` (`2.18.3`) and depends on:
  - `com.agentclientprotocol:acp-core:$acpSdkVersion`
  - `com.agentclientprotocol:acp-json-jackson2:$acpSdkVersion`
  - NEVER depends on `acp-json-jackson3` or Jetty/Servlet ACP modules.
- Package `chaldeas.adapters`:
  - `AcpAgentPreset`: immutable record describing preset agents (`id`, `label`, `command`, `args`, `description`) with built-in presets (e.g., `codex`, `claude-code`, `gemini`, `custom`).
  - `AcpEventListener`: callback interface for `onChunk(sessionId, kind, text)`, `onStatus(sessionId, status, detail)`, `onDiffProposed(proposal)`, and `onError(sessionId, message)`.
  - `AcpClientAdapter` (implements `AutoCloseable`):
    - Connects to STDIO ACP agent subprocess using `StdioAcpClientTransport` with explicit `new JacksonAcpJsonMapper(JacksonAcpJsonMapper.defaultObjectMapper())` and `AcpClient.sync(...)` (or official SDK client builder).
    - Advertises `terminal = false` in client capabilities (no shell/terminal execution).
    - Handles `fs/read_text_file` strictly via `ConfinedFileBridge.resolveConfined(repoRoot, path)` (rejecting `..` traversal and symlink escape).
    - Intercepts `fs/write_text_file` into an in-memory staged Unified Diff proposal (`StagedDiffProposal` with `id`, `targetPath`, `targetKind` [`dsl`|`doc`], `originalContent`, `proposedContent`, `unifiedDiff`, `addedLines`, `removedLines`, `status`), NEVER writing to disk, returning an acknowledgment to the agent, and invoking `listener.onDiffProposed(...)`.

### AC-4 (`SERVER-ACP-REST-01`): Server `AcpSessionManager` & HTTP Routes
- Package `chaldeas.server`:
  - `AcpSessionManager`: manages active ACP session lifecycle, staged diff queue (`ConcurrentHashMap` / synchronized state), prompt cancellation, and delegates diff validation/approval/rejection & ADR drafting to `NgjCoreInvoker`.
  - `NgjCoreInvoker`: adds typed wrappers for `previewDiff`, `approveDslDiff`, `approveDocDiff`, `rejectDiff`, and `createAdrDraft`.
  - `ChaldeasServer` exposes under `LocalSecurityGuard`:
    - `GET /api/acp/agents`
    - `POST /api/acp/session`
    - `POST /api/acp/prompt`
    - `POST /api/acp/cancel`
    - `GET /api/diffs`
    - `POST /api/diffs/{id}/approve`
    - `POST /api/diffs/{id}/reject`
    - `POST /api/adr/draft`

### AC-5 (`SERVER-WS-CONCURRENCY-01`): Thread-Safe WebSocket Streaming
- `ChaldeasServer` maintains per-session `wsSendLocks` (`ConcurrentHashMap<WsContext, Object>`) so all `ctx.send(...)` calls (from `AcpSessionManager` streaming callbacks and `WorkspaceFileWatcher` file-change broadcasts) are serialized per WS session.
- `AcpSessionManager` releases all internal locks before invoking WS broadcast callbacks (no lock-inversion / deadlock under concurrent streaming + HTTP approve/reject + file watcher events).
- WS event payloads use JSON envelopes (`type`: `acp_chunk`, `acp_status`, `diff_proposed`, `diff_resolved`, alongside existing `workspace_updated` / `docs_updated`).

### AC-6 (`SECURITY-BOUNDARY-01`): Local Security, Confinement & FatJar Integrity
- `LocalSecurityGuard` enforces `Host`, `Origin`, and constant-time `X-Chaldeas-Token` (`MessageDigest.isEqual`) on all new `/api/acp/*`, `/api/diffs/*`, `/api/adr/draft` routes and WS upgrades.
- `server/build.gradle.kts` aligns Jackson BOM (`2.18.3`) and `:server:fatJar` succeeds with merged `META-INF/services`.

### AC-7 (`WEB-DIFF-ACP-UI-01`): Web Studio Monaco `DiffEditor` & Right-Pane `AcpChatPanel`
- `web/src/components/DiffReviewEditor.tsx`: renders `@monaco-editor/react` `DiffEditor` for a selected staged diff with Approve, Reject, and "Draft ADR" actions.
- `web/src/components/AcpChatPanel.tsx`: tabbed right-pane panel alongside `SelectionInspector` with agent preset selector, session connect/disconnect, streaming transcript, prompt input showing active `selectedElementIds` badge, cancel button, and pending diffs queue list.
- `web/src/types.ts`, `web/src/rpcClient.ts`, `web/src/App.tsx`, `web/src/styles/index.css`: full REST + WS integration.
- **Zero raw HTML sinks**: NO `dangerouslySetInnerHTML`, `innerHTML`, `outerHTML`, or `document.write` in any new or modified `web/` component.
- `pnpm --dir web run build` passes cleanly.

### AC-8 (`ARCH-GUARDS-01`): Deterministic Guards & Cleanliness
- `node scripts/guards/run-all-guards.mjs`, `node scripts/guards/run-oracle-tests.mjs`, `node --test tests/chaldeas-guards.test.cjs`, `./gradlew --no-daemon check :server:fatJar`, and `pnpm --dir web run build` all pass.
- Zero `@SuppressWarnings` in `.java` files, zero `workspace.json` mutation during DSL diff approval, and `<= 3000` net production LOC.
