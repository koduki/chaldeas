'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const REPO_ROOT = path.resolve(__dirname, '..');

function makeTempDir(prefix) {
  return fs.mkdtempSync(path.join(os.tmpdir(), prefix));
}

test('Chaldeas ship.config.json (Schema v3), AGENTS.md (<= 90 lines), rules, and karakuri.lock.json invariants hold', async () => {
  const { loadShipConfig } = await import('../.agents/skills/ship/scripts/state.mjs');
  const { computeSha256 } = await import('../scripts/guards/core-guards.mjs');

  const cfg = loadShipConfig(REPO_ROOT);
  assert.equal(cfg.schema, 3);
  assert.equal(cfg.project.name, 'Chaldeas');
  assert.equal(cfg.project.repository, 'koduki/chaldeas');
  assert.equal(cfg.project.defaultBranch, 'main');
  assert.equal(cfg.execution.primaryEnvironment, 'remote-agent');
  assert.equal(cfg.oracleTesting.enabled, true);
  assert.equal(cfg.codexReview.requireCrossPassSweep, true);
  assert.equal(cfg.codexReview.requireLocalReviewerBeforePush, true);
  assert.ok(cfg.boundaries.protectedPatterns.includes('(^|/)\\.agents/karakuri\\.lock\\.json$'));

  const agentsMd = fs.readFileSync(path.join(REPO_ROOT, 'AGENTS.md'), 'utf8');
  const lineCount = agentsMd.trimEnd().split(/\r?\n/).length;
  assert.ok(lineCount <= 90, `AGENTS.md must stay <= 90 lines (got ${lineCount})`);
  assert.match(agentsMd, /NOT RUN/);

  const ruleFiles = fs.readdirSync(path.join(REPO_ROOT, '.agents', 'rules')).filter((f) => f.endsWith('.md')).sort();
  assert.deepEqual(ruleFiles, [
    'jvm-yame-and-adapters.md',
    'server-security-and-web.md',
    'specs-docs-and-ci.md',
  ]);

  const lock = JSON.parse(fs.readFileSync(path.join(REPO_ROOT, '.agents', 'karakuri.lock.json'), 'utf8'));
  assert.equal(lock.harness, 'koduki/karakuri-harness');
  assert.equal(lock.version, '0.2.1');
  assert.equal(lock.sourceRef, 'v0.2.1');
  assert.ok(Object.keys(lock.files).length >= 20);
  for (const [rel, meta] of Object.entries(lock.files)) {
    const abs = path.join(REPO_ROOT, rel);
    assert.equal(fs.existsSync(abs), true, `Missing locked Core file: ${rel}`);
    assert.equal(computeSha256(abs), meta.sha256, `SHA-256 mismatch for Core file: ${rel}`);
  }
});

test('run-all-guards passes cleanly on the live Chaldeas repository', async () => {
  const { runGuards } = await import('../scripts/guards/run-all-guards.mjs');
  const report = runGuards(REPO_ROOT, { changedOnly: false });
  assert.equal(report instanceof Promise, false);
  assert.equal(report.passed, true, `Unexpected guard violations: ${JSON.stringify(report.violations, null, 2)}`);
  assert.ok(report.checkedFiles >= 40);
});

test('Chaldeas repo-guards and karakuri-core-integrity catch Java suppressions, security/build drift, YAME IO leaks, Web XSS sinks, and Core tampering', async () => {
  const { runGuards } = await import('../scripts/guards/run-all-guards.mjs');
  const tmp = makeTempDir('chaldeas-guards-test-');

  try {
    const write = (rel, content) => {
      const full = path.join(tmp, rel);
      fs.mkdirSync(path.dirname(full), { recursive: true });
      fs.writeFileSync(full, content, 'utf8');
    };

    // Copy the live repo-guards.mjs plugin into the synthetic repo
    write(
      'scripts/guards/repo-guards.mjs',
      fs.readFileSync(path.join(REPO_ROOT, 'scripts', 'guards', 'repo-guards.mjs'), 'utf8'),
    );

    // 1) Java @SuppressWarnings violation
    write(
      'server/src/main/java/chaldeas/server/Leaky.java',
      '@SuppressWarnings("unchecked")\nclass Leaky {}\n',
    );

    // 2) YAME pure core direct java.io / java.nio.file access (HostBridge.yame stays exempt)
    write(
      'core/src/main/yame/chaldeas/core/bridge/HostBridge.yame',
      '@java_adapter("chaldeas.adapters.ConfinedFileBridge.nowMillis")\npublic extern fn nowMillis() -> Long effects(Clock);\n',
    );
    write(
      'core/src/main/yame/chaldeas/core/service/BadService.yame',
      'val f = java.nio.file.Path.of("/etc/passwd");\n',
    );

    // 3) Web XSS sink outside allowlisted MermaidBlock.tsx / D2Block.tsx
    write(
      'web/src/components/MermaidBlock.tsx',
      'export function MermaidBlock({ svg }: { svg: string }) { return <div dangerouslySetInnerHTML={{ __html: svg }} />; }\n',
    );
    write(
      'web/src/components/EvilPanel.tsx',
      'export function EvilPanel({ html }: { html: string }) { return <div dangerouslySetInnerHTML={{ __html: html }} />; }\n',
    );
    write(
      'web/src/utils/dom.ts',
      'export function inject(el: HTMLElement, h: string) { el.innerHTML = h; }\n',
    );

    // 4) Broken security & build invariants
    write('build.gradle.kts', 'java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }\n');
    write('core/build.gradle.kts', 'plugins { `java-library` }\n');
    write('server/build.gradle.kts', 'application { mainClass.set("wrong.Main") }\n');
    write(
      'server/src/main/java/chaldeas/server/LocalSecurityGuard.java',
      'class LocalSecurityGuard { boolean ok(String a, String b) { return a.equals(b); } }\n',
    );
    write(
      'host-adapters/src/main/java/chaldeas/adapters/ConfinedFileBridge.java',
      'class ConfinedFileBridge { static String read() { return ""; } }\n',
    );

    // 5) Tampered locked Core file detected by karakuri-core-integrity
    write('.agents/skills/ship/scripts/state.mjs', '// modified locally\n');
    write(
      '.agents/karakuri.lock.json',
      JSON.stringify({
        schema: 1,
        harness: 'koduki/karakuri-harness',
        version: '0.2.1',
        files: {
          '.agents/skills/ship/scripts/state.mjs': { sha256: '0000000000000000', mode: '0755' },
        },
      }),
    );

    const report = runGuards(tmp, { changedOnly: false });
    assert.equal(report instanceof Promise, false);
    assert.equal(report.passed, false);

    const ids = new Set(report.violations.map((v) => v.ruleId));
    for (const expected of [
      'chaldeas-no-new-java-suppress',
      'chaldeas-yame-core-isolation',
      'chaldeas-web-html-sink-allowlist',
      'chaldeas-security-and-build-invariants',
      'karakuri-core-integrity',
    ]) {
      assert.ok(ids.has(expected), `Expected ${expected}, got: ${Array.from(ids).join(', ')}`);
    }

    // MermaidBlock.tsx and HostBridge.yame must NOT trigger violations
    assert.equal(
      report.violations.some((v) => v.file.endsWith('MermaidBlock.tsx')),
      false,
    );
    assert.equal(
      report.violations.some((v) => v.file.endsWith('HostBridge.yame')),
      false,
    );
    // EvilPanel.tsx and dom.ts must trigger chaldeas-web-html-sink-allowlist
    assert.equal(
      report.violations.filter((v) => v.ruleId === 'chaldeas-web-html-sink-allowlist').length,
      2,
    );
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});
