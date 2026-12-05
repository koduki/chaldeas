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

function collectFilesRecursive(dirAbs, predicate, out = []) {
  if (!fs.existsSync(dirAbs)) return out;
  for (const entry of fs.readdirSync(dirAbs, { withFileTypes: true })) {
    const abs = path.join(dirAbs, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'build' || entry.name === 'node_modules' || entry.name === 'dist') continue;
      collectFilesRecursive(abs, predicate, out);
    } else if (entry.isFile() && predicate(abs)) {
      out.push(abs);
    }
  }
  return out;
}

function assertZeroHtmlSinks(relPath, content) {
  const lines = content.split(/\r?\n/);
  lines.forEach((line, idx) => {
    const trimmed = line.trim();
    if (trimmed.startsWith('//') || trimmed.startsWith('*')) return;
    for (const sink of [
      /\bdangerouslySetInnerHTML\b/,
      /\.(?:innerHTML|outerHTML)\s*=/,
      /\binsertAdjacentHTML\s*\(/,
      /\bdocument\.write\s*\(/,
    ]) {
      assert.equal(
        sink.test(line),
        false,
        `${relPath}:${idx + 1} must not contain raw HTML sink matching ${sink}`,
      );
    }
  });
}

// =========================================================================
// [AC-3] ACP-SDK-CONFINEMENT-01: Gradle ACP 0.83.0 pins, Jackson 2.18.3 BOM,
//        no jackson3/servlet modules, and :host-adapters ACP adapter contract
// =========================================================================

test('[AC-3] Gradle pins ACP SDK 0.83.0 with Jackson 2.18.3 BOM (no jackson3) and :host-adapters defines confined AcpClientAdapter', () => {
  const gradleProps = readRepoFile('gradle.properties');
  assert.match(gradleProps, /^acpSdkVersion=0\.83\.0$/m, 'gradle.properties must pin acpSdkVersion=0.83.0');

  const hostBuild = readRepoFile('host-adapters/build.gradle.kts');
  assert.match(
    hostBuild,
    /implementation\s*\(\s*enforcedPlatform\s*\(\s*["']com\.fasterxml\.jackson:jackson-bom:[^"']+["']\s*\)\s*\)/,
    'host-adapters/build.gradle.kts must align Jackson via enforcedPlatform("com.fasterxml.jackson:jackson-bom:...")',
  );
  if (/\$jacksonVersion|\$\{jacksonVersion\}/.test(hostBuild)) {
    assert.match(gradleProps, /^jacksonVersion=2\.18\.3$/m, 'gradle.properties must pin jacksonVersion=2.18.3');
  } else {
    assert.match(hostBuild, /com\.fasterxml\.jackson:jackson-bom:2\.18\.3/, 'Jackson BOM must target 2.18.3');
  }
  assert.match(hostBuild, /com\.agentclientprotocol:acp-core:/, 'host-adapters must depend on acp-core');
  assert.match(hostBuild, /com\.agentclientprotocol:acp-json-jackson2:/, 'host-adapters must depend on acp-json-jackson2');
  assert.equal(/acp-json-jackson3/.test(hostBuild), false, 'host-adapters must NEVER depend on acp-json-jackson3');
  assert.equal(
    /acp-(?:jetty|servlet)|jetty-server/.test(hostBuild),
    false,
    'host-adapters must NEVER depend on Jetty/Servlet ACP modules',
  );

  const serverBuild = readRepoFile('server/build.gradle.kts');
  assert.match(
    serverBuild,
    /com\.fasterxml\.jackson:jackson-bom:/,
    'server/build.gradle.kts must align Jackson BOM',
  );
  assert.match(serverBuild, /mainClass\.set\("chaldeas\.server\.ChaldeasServer"\)/);
  assert.match(serverBuild, /register<Jar>\("fatJar"\)/);
  assert.match(serverBuild, /META-INF\/services/, 'server fatJar must explicitly merge META-INF/services');

  const presetJava = readRepoFile('host-adapters/src/main/java/chaldeas/adapters/AcpAgentPreset.java');
  assert.match(presetJava, /\brecord\s+AcpAgentPreset\b/);
  for (const field of ['id', 'label', 'command', 'args', 'description']) {
    assert.match(presetJava, new RegExp(`\\b${field}\\b`), `AcpAgentPreset must include ${field}`);
  }
  for (const presetId of ['codex', 'claude-code', 'gemini', 'custom']) {
    assert.match(presetJava, new RegExp(`"${presetId}"`), `AcpAgentPreset must define built-in preset ${presetId}`);
  }

  const listenerJava = readRepoFile('host-adapters/src/main/java/chaldeas/adapters/AcpEventListener.java');
  assert.match(listenerJava, /\binterface\s+AcpEventListener\b/);
  for (const cb of ['onChunk', 'onStatus', 'onDiffProposed', 'onError']) {
    assert.match(listenerJava, new RegExp(`\\b${cb}\\s*\\(`), `AcpEventListener must declare ${cb}`);
  }

  const proposalJava = readRepoFile('host-adapters/src/main/java/chaldeas/adapters/StagedDiffProposal.java');
  assert.match(proposalJava, /\bStagedDiffProposal\b/);
  for (const field of [
    'id',
    'targetPath',
    'targetKind',
    'originalContent',
    'proposedContent',
    'unifiedDiff',
    'addedLines',
    'removedLines',
    'status',
  ]) {
    assert.match(proposalJava, new RegExp(`\\b${field}\\b`), `StagedDiffProposal must define ${field}`);
  }

  const adapterJava = readRepoFile('host-adapters/src/main/java/chaldeas/adapters/AcpClientAdapter.java');
  assert.match(adapterJava, /implements\s+AutoCloseable\b/);
  assert.match(adapterJava, /\bStdioAcpClientTransport\b/);
  assert.match(adapterJava, /\bJacksonAcpJsonMapper\b/);
  assert.match(adapterJava, /\bAcpClient\b/);
  assert.match(adapterJava, /terminal\s*\(\s*false\s*\)|terminal\s*=\s*false/);
  assert.match(adapterJava, /ConfinedFileBridge\.resolveConfined\s*\(/);
  assert.match(adapterJava, /\bonDiffProposed\s*\(/);
});

// =========================================================================
// [AC-7] WEB-DIFF-ACP-UI-01: Monaco DiffEditor, AcpChatPanel, rpcClient,
//        types, App wiring, and zero raw HTML sinks
// =========================================================================

test('[AC-7] Web Studio provides Monaco DiffReviewEditor, AcpChatPanel, REST/WS wiring, and zero raw HTML sinks', () => {
  const diffEditorTsx = readRepoFile('web/src/components/DiffReviewEditor.tsx');
  assert.match(diffEditorTsx, /\bDiffReviewEditor\b/, 'DiffReviewEditor.tsx must export DiffReviewEditor');
  assert.match(diffEditorTsx, /@monaco-editor\/react/, 'DiffReviewEditor.tsx must import from @monaco-editor/react');
  assert.match(diffEditorTsx, /\bDiffEditor\b/, 'DiffReviewEditor.tsx must use Monaco DiffEditor');
  assert.match(diffEditorTsx, /<\s*DiffEditor\b/, 'DiffReviewEditor.tsx must render <DiffEditor>');
  assert.match(diffEditorTsx, /Approve/i, 'DiffReviewEditor.tsx must provide Approve action');
  assert.match(diffEditorTsx, /Reject/i, 'DiffReviewEditor.tsx must provide Reject action');
  assert.match(diffEditorTsx, /Draft ADR|ADR/i, 'DiffReviewEditor.tsx must provide Draft ADR action');
  assertZeroHtmlSinks('web/src/components/DiffReviewEditor.tsx', diffEditorTsx);

  const acpChatTsx = readRepoFile('web/src/components/AcpChatPanel.tsx');
  assert.match(acpChatTsx, /\bAcpChatPanel\b/, 'AcpChatPanel.tsx must export AcpChatPanel');
  assert.match(acpChatTsx, /selectedElementIds|selectedNodeIds/, 'AcpChatPanel.tsx must display active selection badge');
  assert.match(acpChatTsx, /Cancel/i, 'AcpChatPanel.tsx must provide Cancel action');
  assertZeroHtmlSinks('web/src/components/AcpChatPanel.tsx', acpChatTsx);

  const typesTs = readRepoFile('web/src/types.ts');
  for (const dto of ['AcpAgentPreset', 'StagedDiffProposal', 'AdrDraft']) {
    assert.match(typesTs, new RegExp(`\\b${dto}\\b`), `web/src/types.ts must define ${dto}`);
  }
  assertZeroHtmlSinks('web/src/types.ts', typesTs);

  const rpcClientTs = readRepoFile('web/src/rpcClient.ts');
  for (const endpoint of ['/api/acp/agents', '/api/acp/session', '/api/acp/prompt', '/api/acp/cancel', '/api/diffs', '/api/adr/draft']) {
    assert.match(rpcClientTs, new RegExp(endpoint.replace(/\//g, '\\/')), `web/src/rpcClient.ts must integrate ${endpoint}`);
  }
  assert.match(rpcClientTs, /\/approve\b/, 'web/src/rpcClient.ts must call /api/diffs/{id}/approve');
  assert.match(rpcClientTs, /\/reject\b/, 'web/src/rpcClient.ts must call /api/diffs/{id}/reject');
  assertZeroHtmlSinks('web/src/rpcClient.ts', rpcClientTs);

  const appTsx = readRepoFile('web/src/App.tsx');
  assert.match(appTsx, /\bDiffReviewEditor\b/, 'App.tsx must wire DiffReviewEditor');
  assert.match(appTsx, /\bAcpChatPanel\b/, 'App.tsx must wire AcpChatPanel');
  for (const wsType of ['acp_chunk', 'acp_status', 'diff_proposed', 'diff_resolved']) {
    assert.match(appTsx, new RegExp(`\\b${wsType}\\b`), `App.tsx must handle WS event ${wsType}`);
  }
  assertZeroHtmlSinks('web/src/App.tsx', appTsx);

  // Enforce zero raw HTML sinks across all web/src/ files outside allowlisted diagram blocks
  const allowlisted = new Set([
    'web/src/components/MermaidBlock.tsx',
    'web/src/components/D2Block.tsx',
  ]);
  const webFiles = collectFilesRecursive(
    path.join(REPO_ROOT, 'web/src'),
    (p) => /\.(?:ts|tsx|js|jsx)$/.test(p),
  );
  for (const abs of webFiles) {
    const rel = path.relative(REPO_ROOT, abs).replace(/\\/g, '/');
    if (allowlisted.has(rel)) continue;
    assertZeroHtmlSinks(rel, fs.readFileSync(abs, 'utf8'));
  }
});

// =========================================================================
// [AC-8] ARCH-GUARDS-01: Pure :core isolation, DiffReviewFlow & ADR contracts,
//        server concurrency wiring, zero @SuppressWarnings, and guards pass
// =========================================================================

test('[AC-8] Pure :core isolation, Phase 3b YAME/Server contracts, zero @SuppressWarnings in Java, and guards pass', async () => {
  const reviewEngineYame = readRepoFile('core/src/main/yame/chaldeas/core/review/ReviewEngine.yame');
  assert.match(reviewEngineYame, /^package\s+chaldeas\.core\.review;/m);
  assert.match(reviewEngineYame, /@must_resolve/);
  assert.match(reviewEngineYame, /public\s+protocol\s+DiffReviewFlow\b/);
  for (const sym of ['Pending', 'Validated', 'Approved', 'Rejected', 'validate', 'approve', 'reject', 'buildDiffSummary']) {
    assert.match(reviewEngineYame, new RegExp(`\\b${sym}\\b`), `ReviewEngine.yame must declare ${sym}`);
  }
  assert.equal(
    /\b(?:java\.io\.|java\.nio\.file\.|java\.net\.|io\.javalin\.)/.test(reviewEngineYame),
    false,
    'ReviewEngine.yame must have zero direct host I/O or network imports',
  );

  const modelYame = readRepoFile('core/src/main/yame/chaldeas/core/model/Model.yame');
  for (const dto of ['DiffSummary', 'AdrDraft', 'DiffApprovalResult', 'DiffRejectionResult']) {
    assert.match(modelYame, new RegExp(`\\brecord\\s+${dto}\\b`), `Model.yame must declare ${dto}`);
  }
  const jsonCodecRecordPattern = /@derive\(JsonCodec\)\s*[\r\n]+\s*(?:public\s+)?record\s+[A-Za-z0-9_]+\s*\(([^)]*)\)/g;
  let codecMatch;
  while ((codecMatch = jsonCodecRecordPattern.exec(modelYame)) !== null) {
    assert.equal(
      /\b(?:Untrusted|Validated|ProtocolToken)\s*</.test(codecMatch[1]),
      false,
      `@derive(JsonCodec) record must not embed Untrusted/Validated/ProtocolToken: ${codecMatch[0]}`,
    );
  }

  const workspaceServiceYame = readRepoFile('core/src/main/yame/chaldeas/core/service/WorkspaceService.yame');
  for (const fnName of ['previewDiff', 'approveDslDiff', 'approveDocDiff', 'rejectDiff', 'createAdrDraft']) {
    assert.match(workspaceServiceYame, new RegExp(`\\bfn\\s+${fnName}\\b`), `WorkspaceService.yame must declare ${fnName}`);
  }
  assert.equal(
    /\b(?:java\.io\.|java\.nio\.file\.|java\.net\.|io\.javalin\.)/.test(workspaceServiceYame),
    false,
    'WorkspaceService.yame must have zero direct host I/O or network imports',
  );

  // Also ensure ALL .yame files outside HostBridge.yame have zero direct host I/O/net imports
  const yameFiles = collectFilesRecursive(path.join(REPO_ROOT, 'core/src/main/yame'), (p) => p.endsWith('.yame'));
  for (const abs of yameFiles) {
    const rel = path.relative(REPO_ROOT, abs).replace(/\\/g, '/');
    if (rel === 'core/src/main/yame/chaldeas/core/bridge/HostBridge.yame') continue;
    const text = fs.readFileSync(abs, 'utf8');
    assert.equal(
      /\b(?:java\.io\.|java\.nio\.file\.|java\.net\.|io\.javalin\.)/.test(text),
      false,
      `${rel} must never import java.io/java.nio.file/java.net/io.javalin outside HostBridge.yame`,
    );
  }

  const invokerJava = readRepoFile('server/src/main/java/chaldeas/server/NgjCoreInvoker.java');
  for (const fnName of ['previewDiff', 'approveDslDiff', 'approveDocDiff', 'rejectDiff', 'createAdrDraft']) {
    assert.match(invokerJava, new RegExp(`\\b${fnName}\\s*\\(`), `NgjCoreInvoker must expose ${fnName}`);
  }

  const sessionMgrJava = readRepoFile('server/src/main/java/chaldeas/server/AcpSessionManager.java');
  assert.match(sessionMgrJava, /\bclass\s+AcpSessionManager\b/);
  assert.match(sessionMgrJava, /\bConcurrentHashMap\b/);

  const serverJava = readRepoFile('server/src/main/java/chaldeas/server/ChaldeasServer.java');
  assert.match(serverJava, /\bwsSendLocks\b/);
  assert.match(serverJava, /ConcurrentHashMap/);
  for (const route of ['/api/acp/agents', '/api/acp/session', '/api/acp/prompt', '/api/acp/cancel', '/api/diffs', '/api/adr/draft']) {
    assert.match(serverJava, new RegExp(route.replace(/\//g, '\\/')), `ChaldeasServer must expose ${route}`);
  }

  // Zero @SuppressWarnings across all Java source and test files
  const javaFiles = [
    ...collectFilesRecursive(path.join(REPO_ROOT, 'core'), (p) => p.endsWith('.java')),
    ...collectFilesRecursive(path.join(REPO_ROOT, 'host-adapters'), (p) => p.endsWith('.java')),
    ...collectFilesRecursive(path.join(REPO_ROOT, 'server'), (p) => p.endsWith('.java')),
  ];
  for (const abs of javaFiles) {
    const rel = path.relative(REPO_ROOT, abs).replace(/\\/g, '/');
    const text = fs.readFileSync(abs, 'utf8');
    assert.equal(/@SuppressWarnings\b/.test(text), false, `${rel} must not contain @SuppressWarnings`);
  }

  // Non-ignorable repository guards must pass cleanly
  const { runGuards } = await import('../../scripts/guards/run-all-guards.mjs');
  const guardReport = runGuards(REPO_ROOT, { changedOnly: false });
  assert.equal(guardReport.passed, true, `Guards failed: ${JSON.stringify(guardReport.violations, null, 2)}`);
});
