#!/usr/bin/env node
/**
 * Karakuri Harness unified guard runner (pre-commit, PostToolUse hook, and CI).
 * Executes immutable Core guards (`core-guards.mjs`) and, if present, loads
 * repository-specific Overlay guards from `scripts/guards/repo-guards.mjs`.
 *
 * Design principles:
 * - Zero external dependencies (runs on standard Node 22+).
 * - Cannot be bypassed with inline ignore comments.
 * - Dynamically resolves `repo-guards.mjs` relative to `repoRoot` with mtime cache-busting.
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import {
  isTextCodeFile,
  listTrackedFiles,
  loadShipConfigSafe,
  runCoreGuards,
} from "./core-guards.mjs";

export async function runGuards(repoRoot, options = {}) {
  const resolvedRoot = path.resolve(repoRoot);
  const { changedOnly = false } = options;
  const config = options.config || loadShipConfigSafe(resolvedRoot);
  const files = options.files || listTrackedFiles(resolvedRoot, changedOnly);
  const violations = [];

  runCoreGuards(resolvedRoot, {
    changedOnly,
    config,
    files,
    violations,
  });

  const shouldCheck = (targetRel) => !changedOnly || files.includes(targetRel);
  const addViolation = (ruleId, file, line, detail, remediation) => {
    violations.push({ ruleId, file, line, detail, remediation });
  };
  const readText = (rel) => fs.readFileSync(path.join(resolvedRoot, rel), "utf8");

  const repoGuardsAbs = path.join(resolvedRoot, "scripts", "guards", "repo-guards.mjs");
  if (fs.existsSync(repoGuardsAbs)) {
    try {
      const mtimeMs = Math.trunc(fs.statSync(repoGuardsAbs).mtimeMs);
      const pluginUrl = `${pathToFileURL(repoGuardsAbs).href}?mtime=${mtimeMs}`;
      const plugin = await import(pluginUrl);
      if (typeof plugin.runRepoGuards === "function") {
        await plugin.runRepoGuards({
          repoRoot: resolvedRoot,
          files,
          changedOnly,
          config,
          shouldCheck,
          addViolation,
          readText,
          isTextCodeFile,
        });
      }
    } catch (err) {
      addViolation(
        "repo-guards-load-error",
        "scripts/guards/repo-guards.mjs",
        1,
        `Failed to execute repo-guards.mjs plugin: ${err.message}`,
        "Fix syntax or runtime errors in scripts/guards/repo-guards.mjs.",
      );
    }
  }

  return {
    passed: violations.length === 0,
    checkedFiles: files.length,
    changedOnly,
    violationCount: violations.length,
    violations,
  };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = new Set(process.argv.slice(2));
  const changedOnly = args.has("--changed-only");
  const asJson = args.has("--json");
  const repoRoot = process.cwd();
  const cfg = loadShipConfigSafe(repoRoot);
  const projectName = cfg?.project?.name || "Karakuri";
  const report = await runGuards(repoRoot, { changedOnly, config: cfg });

  if (asJson) {
    console.log(JSON.stringify(report, null, 2));
  } else if (report.passed) {
    console.log(
      `OK: ${projectName} non-ignorable guards passed (${report.checkedFiles} files checked${changedOnly ? ", changed-only" : ""}).`,
    );
  } else {
    console.error(`GUARD FAILED (${report.violationCount} violation(s)):`);
    for (const v of report.violations) {
      console.error(`- ${v.file}:${v.line} [${v.ruleId}] ${v.detail}`);
      console.error(`  Remediation: ${v.remediation}`);
    }
  }
  process.exit(report.passed ? 0 : 1);
}
