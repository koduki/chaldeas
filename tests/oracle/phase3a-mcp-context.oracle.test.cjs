'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const REPO_ROOT = path.resolve(__dirname, '../..');

function readRepoFile(rel) {
  const full = path.join(REPO_ROOT, rel);
  assert.equal(fs.existsSync(full), true, `Missing required file: ${rel}`);
  return fs.readFileSync(full, 'utf8');
}

// =========================================================================
// [AC-7] WEB-INSPECTOR-01: Multi-selection lifted from StudioCanvas with
//        loop guard, SelectionInspector right pane, zero HTML sinks, RPC
// =========================================================================

test('[AC-7] Web Studio wires multi-selection loop guard, SelectionInspector without HTML sinks, and validateDsl/getSelectionContext RPC', () => {
  const typesTs = readRepoFile('web/src/types.ts');
  for (const dto of [
    'DslValidationResult',
    'InspectionSummaryCounts',
    'SelectionContextResult',
    'SelectedNodeContext',
    'SelectedEdgeContext',
    'NeighborRelation',
    'DslExcerpt',
    'LinkedDocContext',
  ]) {
    assert.match(typesTs, new RegExp(`\\b${dto}\\b`), `web/src/types.ts must define ${dto}`);
  }

  const rpcClientTs = readRepoFile('web/src/rpcClient.ts');
  assert.match(rpcClientTs, /\bvalidateDsl\b/, 'web/src/rpcClient.ts must expose validateDsl');
  assert.match(rpcClientTs, /\bgetSelectionContext\b/, 'web/src/rpcClient.ts must expose getSelectionContext');
  assert.match(rpcClientTs, /dsl\/validate|\/api\/validate/, 'validateDsl must call dsl/validate or /api/validate');
  assert.match(rpcClientTs, /selection\/context|\/api\/selection\/context/, 'getSelectionContext must call selection/context or /api/selection/context');

  const studioCanvasTsx = readRepoFile('web/src/components/StudioCanvas.tsx');
  assert.match(studioCanvasTsx, /\bonSelectionChange\b/, 'StudioCanvas.tsx must expose and wire onSelectionChange');
  assert.match(studioCanvasTsx, /\buseRef\b/, 'StudioCanvas.tsx must guard selection updates with useRef to avoid render/RPC loops');

  const inspectorTsx = readRepoFile('web/src/components/SelectionInspector.tsx');
  assert.match(inspectorTsx, /\bSelectionInspector\b/, 'SelectionInspector.tsx must export SelectionInspector');

  // Strict zero HTML sink check
  for (const forbiddenSink of [
    /\bdangerouslySetInnerHTML\b/,
    /\.innerHTML\s*=/,
    /\.outerHTML\s*=/,
    /\binsertAdjacentHTML\s*\(/,
    /\bdocument\.write\s*\(/,
  ]) {
    assert.equal(
      forbiddenSink.test(inspectorTsx),
      false,
      `SelectionInspector.tsx must not contain HTML injection sink matching ${forbiddenSink}`,
    );
  }

  // Required SelectionInspector capabilities: excerpts, linked ADRs, neighbors, validate trigger, copy AI context
  assert.match(inspectorTsx, /dslExcerpts/, 'SelectionInspector must render DSL excerpts');
  assert.match(inspectorTsx, /linkedDocs/, 'SelectionInspector must render linked ADRs/docs');
  assert.match(inspectorTsx, /incomingRelations|outgoingRelations/, 'SelectionInspector must render neighbor relations');
  assert.match(inspectorTsx, /Copy AI Context.*Prompt|Prompt/i, 'SelectionInspector must provide Copy AI Context (Prompt) action');
  assert.match(inspectorTsx, /Copy AI Context.*JSON|JSON/i, 'SelectionInspector must provide Copy AI Context (JSON) action');

  const appTsx = readRepoFile('web/src/App.tsx');
  assert.match(appTsx, /\bSelectionInspector\b/, 'App.tsx must import and render SelectionInspector');
  assert.match(appTsx, /\bselectedNodeIds\b/, 'App.tsx must manage selectedNodeIds multi-selection state');
  assert.match(appTsx, /\bselectedEdgeIds\b/, 'App.tsx must manage selectedEdgeIds multi-selection state');
  assert.match(appTsx, /\bonSelectionChange\b/, 'App.tsx must pass onSelectionChange to StudioCanvas');
  assert.match(appTsx, /\bvalidateDsl\b/, 'App.tsx must wire validateDsl');
  assert.match(appTsx, /\bgetSelectionContext\b/, 'App.tsx must wire getSelectionContext');
});

// =========================================================================
// [AC-8] BUILD-GUARDS-FATJAR-01: MCP SDK 2.1.0 pins (no jackson3/mcp),
//        SLF4J stderr routing, pure YAME IFC/context, fatJar service merge
// =========================================================================

test('[AC-8] Gradle MCP 2.1.0 pins, host-adapters decoupling, pure YAME ContextEngine/IFC, SLF4J stderr, fatJar service merge, and guards hold', async () => {
  const gradleProps = readRepoFile('gradle.properties');
  assert.match(gradleProps, /^mcpSdkVersion=2\.1\.0$/m, 'gradle.properties must pin mcpSdkVersion=2.1.0');

  const hostBuild = readRepoFile('host-adapters/build.gradle.kts');
  assert.match(hostBuild, /io\.modelcontextprotocol\.sdk:mcp-bom:/, 'host-adapters must import mcp-bom');
  assert.match(hostBuild, /io\.modelcontextprotocol\.sdk:mcp-core\b/, 'host-adapters must depend on mcp-core');
  assert.match(hostBuild, /io\.modelcontextprotocol\.sdk:mcp-json-jackson2\b/, 'host-adapters must depend on mcp-json-jackson2');
  assert.equal(/mcp-json-jackson3/.test(hostBuild), false, 'host-adapters must NEVER depend on mcp-json-jackson3');
  assert.equal(/io\.modelcontextprotocol\.sdk:mcp["']/.test(hostBuild), false,
    'host-adapters must NEVER depend on io.modelcontextprotocol.sdk:mcp meta-artifact');

  const executorJava = readRepoFile('host-adapters/src/main/java/chaldeas/adapters/McpToolExecutor.java');
  assert.match(executorJava, /interface\s+McpToolExecutor\b/);
  assert.match(executorJava, /record\s+ToolCallOutcome\s*\(\s*boolean\s+ok\s*,\s*String\s+payloadOrError\s*\)/);
  for (const method of [
    'validateDsl',
    'inspectWorkspace',
    'getWorkspaceSummary',
    'getSelectionContext',
    'listDocs',
    'readDoc',
    'saveDsl',
    'saveDoc',
  ]) {
    assert.match(executorJava, new RegExp(`\\b${method}\\s*\\(`), `McpToolExecutor must declare ${method}`);
  }
  assert.equal(/System\.out\.print/.test(executorJava), false, 'McpToolExecutor must never write to System.out');

  const adapterJava = readRepoFile('host-adapters/src/main/java/chaldeas/adapters/McpServerAdapter.java');
  assert.match(adapterJava, /implements\s+AutoCloseable/);
  assert.match(adapterJava, /\bstartStdio\s*\(/);
  assert.match(adapterJava, /\bStdioServerTransportProvider\b/);
  assert.match(adapterJava, /\bJacksonMcpJsonMapper\b/);
  assert.match(adapterJava, /\bDefaultJsonSchemaValidator\b/);
  for (const toolName of [
    'validate_dsl',
    'inspect_workspace',
    'get_workspace_summary',
    'get_selection_context',
    'list_docs',
    'read_doc',
    'save_dsl',
    'save_doc',
  ]) {
    assert.match(adapterJava, new RegExp(`"${toolName}"`), `McpServerAdapter must register tool ${toolName}`);
  }
  assert.equal(/System\.out\.print/.test(adapterJava), false, 'McpServerAdapter must never write to System.out');

  const simpleLogger = readRepoFile('server/src/main/resources/simplelogger.properties');
  assert.match(simpleLogger, /^org\.slf4j\.simpleLogger\.logFile=System\.err$/m);
  assert.match(simpleLogger, /^org\.slf4j\.simpleLogger\.defaultLogLevel=warn$/m);
  assert.match(simpleLogger, /^org\.slf4j\.simpleLogger\.showDateTime=false$/m);

  const serverBuild = readRepoFile('server/build.gradle.kts');
  assert.match(serverBuild, /dev\.yame:yame-runtime/, 'server/build.gradle.kts must depend on dev.yame:yame-runtime');
  assert.match(serverBuild, /mainClass\.set\("chaldeas\.server\.ChaldeasServer"\)/);
  assert.match(serverBuild, /register<Jar>\("fatJar"\)/);
  assert.match(serverBuild, /META-INF\/services/, 'server fatJar must explicitly merge META-INF/services');
  assert.match(serverBuild, /META-INF\/\*\.SF/);
  assert.match(serverBuild, /META-INF\/\*\.DSA/);
  assert.match(serverBuild, /META-INF\/\*\.RSA/);

  const contextEngineYame = readRepoFile('core/src/main/yame/chaldeas/core/context/ContextEngine.yame');
  assert.match(contextEngineYame, /\bsummarizeViolations\b/);
  assert.match(contextEngineYame, /\bbuildWorkspaceSummary\b/);
  assert.match(contextEngineYame, /\bbuildSelectionContext\b/);
  assert.match(contextEngineYame, /effects\(\s*\)/);
  assert.equal(
    /\b(?:java\.io\.|java\.nio\.file\.|java\.net\.|io\.javalin\.)/.test(contextEngineYame),
    false,
    'ContextEngine.yame must have zero direct host I/O or network imports',
  );

  const workspaceServiceYame = readRepoFile('core/src/main/yame/chaldeas/core/service/WorkspaceService.yame');
  assert.match(workspaceServiceYame, /Untrusted<\s*String\s*>/);
  assert.match(workspaceServiceYame, /Validated<\s*String\s*>/);
  assert.match(workspaceServiceYame, /\bValidationError\b/);
  for (const fn of [
    'validateDslSyntax',
    'validateDocPath',
    'validateDocContent',
    'saveUntrustedDsl',
    'saveUntrustedDoc',
    'validateDsl',
    'inspectWorkspace',
    'getWorkspaceSummary',
    'getSelectionContext',
  ]) {
    assert.match(workspaceServiceYame, new RegExp(`\\bfn\\s+${fn}\\b`), `WorkspaceService.yame must declare ${fn}`);
  }
  assert.equal(
    /\b(?:java\.io\.|java\.nio\.file\.|java\.net\.|io\.javalin\.)/.test(workspaceServiceYame),
    false,
    'WorkspaceService.yame must have zero direct host I/O or network imports',
  );

  const modelYame = readRepoFile('core/src/main/yame/chaldeas/core/model/Model.yame');
  for (const dto of [
    'DslValidationResult',
    'InspectionSummaryCounts',
    'WorkspaceInspectionResult',
    'WorkspaceSummaryResult',
    'SelectionContextRequest',
    'SelectedNodeContext',
    'SelectedEdgeContext',
    'NeighborRelation',
    'DslExcerpt',
    'LinkedDocContext',
    'SelectionContextResult',
  ]) {
    assert.match(modelYame, new RegExp(`\\brecord\\s+${dto}\\b`), `Model.yame must declare ${dto}`);
  }
  // YAME-SCHEMA-001: zero Untrusted/Validated fields inside @derive(JsonCodec) records
  const jsonCodecRecordPattern = /@derive\(JsonCodec\)\s*[\r\n]+\s*(?:public\s+)?record\s+[A-Za-z0-9_]+\s*\(([^)]*)\)/g;
  let codecMatch;
  while ((codecMatch = jsonCodecRecordPattern.exec(modelYame)) !== null) {
    assert.equal(
      /\b(?:Untrusted|Validated)\s*</.test(codecMatch[1]),
      false,
      `@derive(JsonCodec) record must not embed Untrusted/Validated fields: ${codecMatch[0]}`,
    );
  }

  const invokerJava = readRepoFile('server/src/main/java/chaldeas/server/NgjCoreInvoker.java');
  assert.match(invokerJava, /UntrustedValue\.of\s*\(/, 'NgjCoreInvoker must wrap external strings with UntrustedValue.of(...)');
  for (const method of ['validateDsl', 'inspectWorkspace', 'getWorkspaceSummary', 'getSelectionContext']) {
    assert.match(invokerJava, new RegExp(`\\b${method}\\s*\\(`), `NgjCoreInvoker must expose ${method}`);
  }

  const serverJava = readRepoFile('server/src/main/java/chaldeas/server/ChaldeasServer.java');
  assert.match(serverJava, /--mcp-stdio/, 'ChaldeasServer must handle --mcp-stdio');
  assert.match(serverJava, /System\.setOut\(\s*System\.err\s*\)/, 'ChaldeasServer --mcp-stdio must redirect System.out to System.err');
  assert.match(serverJava, /\/api\/validate/);
  assert.match(serverJava, /\/api\/selection\/context/);
  assert.match(serverJava, /dsl\/validate/);
  assert.match(serverJava, /selection\/context/);

  // Non-ignorable repository guards must pass cleanly
  const { runGuards } = await import('../../scripts/guards/run-all-guards.mjs');
  const guardReport = runGuards(REPO_ROOT, { changedOnly: false });
  assert.equal(guardReport.passed, true, `Guards failed: ${JSON.stringify(guardReport.violations, null, 2)}`);
});
