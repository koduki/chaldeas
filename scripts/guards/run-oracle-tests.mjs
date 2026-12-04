#!/usr/bin/env node
/**
 * Config-driven clean-room oracle test discoverer and runner (karakuri-harness Core).
 * Reads `oracleTesting.discovery` and `oracleTesting.locations` from `.agents/ship.config.json`.
 *
 * Options:
 *   --require-non-empty : fail if zero oracle test files exist (used after S3a).
 *   --json              : print machine-readable summary.
 */
import fs from "node:fs";
import path from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

function loadShipConfig(repoRoot) {
  const cfgPath = path.join(repoRoot, ".agents", "ship.config.json");
  if (!fs.existsSync(cfgPath)) return {};
  try {
    return JSON.parse(fs.readFileSync(cfgPath, "utf8"));
  } catch {
    return {};
  }
}

function inferJvmDirsFromLocations(locations = {}) {
  const inferred = [];
  for (const [key, pattern] of Object.entries(locations || {})) {
    if (typeof pattern !== "string") continue;
    const clean = pattern.replace(/\\/g, "/");
    if (clean.endsWith("OracleTest.java") || clean.endsWith("OracleTest.kt")) {
      const dir = path.posix.dirname(clean);
      const suffix = clean.endsWith(".kt") ? "OracleTest.kt" : "OracleTest.java";
      if (dir && dir !== ".") {
        inferred.push({
          key,
          dir,
          suffix,
          note: `JVM oracle tests under ${dir} execute via the repository's Gradle/JVM test runner.`,
        });
      }
    }
  }
  return inferred;
}

export function discoverOracleTests(repoRoot) {
  const cfg = loadShipConfig(repoRoot);
  const discovery = cfg?.oracleTesting?.discovery || {};
  const nodeDirRel = discovery.nodeDir || "tests/oracle";
  const pythonDirRel = discovery.pythonDir || "tests/oracle";

  const nodeFiles = [];
  const pythonFiles = [];
  const jvmFiles = [];
  const jvmNotes = [];

  const nodeDirAbs = path.join(repoRoot, nodeDirRel);
  if (fs.existsSync(nodeDirAbs)) {
    for (const entry of fs.readdirSync(nodeDirAbs, { withFileTypes: true })) {
      if (entry.isFile() && entry.name.endsWith(".oracle.test.cjs")) {
        nodeFiles.push(path.posix.join(nodeDirRel.replace(/\\/g, "/"), entry.name));
      }
    }
  }

  const pythonDirAbs = path.join(repoRoot, pythonDirRel);
  if (fs.existsSync(pythonDirAbs)) {
    for (const entry of fs.readdirSync(pythonDirAbs, { withFileTypes: true })) {
      if (entry.isFile() && /^test_.*_oracle\.py$/.test(entry.name)) {
        pythonFiles.push(path.posix.join(pythonDirRel.replace(/\\/g, "/"), entry.name));
      }
    }
  }

  const jvmDirs = Array.isArray(discovery.jvmDirs)
    ? discovery.jvmDirs
    : inferJvmDirsFromLocations(cfg?.oracleTesting?.locations);

  const seenJvm = new Set();
  for (const spec of jvmDirs) {
    if (!spec?.dir) continue;
    const suffix = spec.suffix || "OracleTest.java";
    const absDir = path.join(repoRoot, spec.dir);
    let foundInDir = 0;
    if (fs.existsSync(absDir)) {
      for (const entry of fs.readdirSync(absDir, { withFileTypes: true })) {
        if (entry.isFile() && entry.name.endsWith(suffix)) {
          const rel = path.relative(repoRoot, path.join(absDir, entry.name)).replace(/\\/g, "/");
          if (!seenJvm.has(rel)) {
            seenJvm.add(rel);
            jvmFiles.push(rel);
            foundInDir += 1;
          }
        }
      }
    }
    if (foundInDir > 0 && spec.note) {
      jvmNotes.push(spec.note);
    }
  }

  return {
    nodeFiles: nodeFiles.sort(),
    pythonFiles: pythonFiles.sort(),
    jvmFiles: jvmFiles.sort(),
    jvmNotes,
    pythonDir: pythonDirRel,
    total: nodeFiles.length + pythonFiles.length + jvmFiles.length,
  };
}

export function runOracleSuites(repoRoot, options = {}) {
  const { requireNonEmpty = false } = options;
  const discovered = discoverOracleTests(repoRoot);
  const runs = [];
  let passed = true;

  if (requireNonEmpty && discovered.total === 0) {
    return {
      passed: false,
      discovered,
      runs,
      error: "No oracle test files found in configured oracle directories despite --require-non-empty.",
    };
  }

  if (discovered.nodeFiles.length > 0) {
    const res = spawnSync(process.execPath, ["--test", ...discovered.nodeFiles], {
      cwd: repoRoot,
      encoding: "utf8",
    });
    runs.push({
      runner: "node",
      files: discovered.nodeFiles,
      exitCode: res.status ?? 1,
      output: `${res.stdout || ""}\n${res.stderr || ""}`.trim().slice(-2000),
    });
    if (res.status !== 0) passed = false;
  }

  if (discovered.pythonFiles.length > 0) {
    const res = spawnSync("python3", ["-m", "unittest", "discover", "-s", discovered.pythonDir, "-p", "test_*_oracle.py", "-v"], {
      cwd: repoRoot,
      encoding: "utf8",
    });
    runs.push({
      runner: "python",
      files: discovered.pythonFiles,
      exitCode: res.status ?? 1,
      output: `${res.stdout || ""}\n${res.stderr || ""}`.trim().slice(-2000),
    });
    if (res.status !== 0) passed = false;
  }

  return {
    passed,
    discovered,
    jvmNote: discovered.jvmNotes.length > 0 ? discovered.jvmNotes.join(" ") : null,
    runs,
  };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = new Set(process.argv.slice(2));
  const result = runOracleSuites(process.cwd(), {
    requireNonEmpty: args.has("--require-non-empty"),
  });

  if (args.has("--json")) {
    console.log(JSON.stringify(result, null, 2));
  } else if (result.passed) {
    console.log(
      `OK: Oracle test runner passed (node=${result.discovered.nodeFiles.length}, python=${result.discovered.pythonFiles.length}, jvm=${result.discovered.jvmFiles.length}).`,
    );
  } else {
    console.error("ORACLE TESTS FAILED:");
    if (result.error) console.error(result.error);
    for (const r of result.runs) {
      if (r.exitCode !== 0) {
        console.error(`[${r.runner}] exit=${r.exitCode}\n${r.output}`);
      }
    }
  }
  process.exit(result.passed ? 0 : 1);
}
