/**
 * Chaldeas-specific deterministic guard plugin (Overlay).
 * Loaded dynamically by `scripts/guards/run-all-guards.mjs`.
 */
import fs from "node:fs";
import path from "node:path";

const ALLOWED_JAVA_SUPPRESSIONS = new Map();

const ALLOWED_REACT_HTML_SINKS = new Set([
  "web/src/components/MermaidBlock.tsx",
  "web/src/components/D2Block.tsx",
]);

export function runRepoGuards({
  repoRoot,
  files,
  shouldCheck,
  addViolation,
  readText,
}) {
  for (const rel of files) {
    // 1) Block unapproved @SuppressWarnings in Java
    if (rel.endsWith(".java")) {
      const content = readText(rel);
      const lines = content.split("\n");
      lines.forEach((lineText, idx) => {
        const m = lineText.match(/@SuppressWarnings\([^)]*\)/);
        if (m) {
          const allowed = ALLOWED_JAVA_SUPPRESSIONS.get(rel);
          if (!allowed || !allowed.has(m[0])) {
            addViolation(
              "chaldeas-no-new-java-suppress",
              rel,
              idx + 1,
              `Unapproved Java suppression '${m[0]}'`,
              "Resolve the Java compiler/lint warning cleanly instead of adding @SuppressWarnings.",
            );
          }
        }
      });
    }

    // 2) Keep :core YAME modules isolated from direct java.io/nio.file/net/javalin (except HostBridge.yame)
    if (rel.startsWith("core/src/main/ngj/") && rel.endsWith(".ngj")) {
      addViolation(
        "chaldeas-yame-core-isolation",
        rel,
        1,
        `Legacy .ngj file '${rel}' must be migrated to core/src/main/yame/*.yame`,
        "Move YAME core sources under core/src/main/yame/ with the .yame extension (dev.yame Gradle plugin).",
      );
    }

    if (
      rel.startsWith("core/src/main/yame/") &&
      rel.endsWith(".yame") &&
      rel !== "core/src/main/yame/chaldeas/core/bridge/HostBridge.yame"
    ) {
      const content = readText(rel);
      const lines = content.split("\n");
      lines.forEach((lineText, idx) => {
        const ioMatch = lineText.match(/\b(?:java\.io\.|java\.nio\.file\.|java\.net\.|io\.javalin\.)/);
        if (ioMatch) {
          addViolation(
            "chaldeas-yame-core-isolation",
            rel,
            idx + 1,
            `Direct host I/O/network reference '${ioMatch[0]}' inside pure YAME module`,
            "Route host I/O and network effects through @java_adapter declarations in core/src/main/yame/chaldeas/core/bridge/HostBridge.yame.",
          );
        }
      });
    }

    // 3) Restrict raw HTML injection sinks across web/src/ to allowlisted SVG diagram blocks only
    if (rel.startsWith("web/src/") && /\.(?:ts|tsx|js|jsx)$/.test(rel)) {
      const content = readText(rel);
      const lines = content.split("\n");
      lines.forEach((lineText, idx) => {
        const trimmed = lineText.trim();
        if (trimmed.startsWith("//") || trimmed.startsWith("*")) return;
        const dangerousMatch = lineText.match(/\bdangerouslySetInnerHTML\b/);
        if (dangerousMatch && !ALLOWED_REACT_HTML_SINKS.has(rel)) {
          addViolation(
            "chaldeas-web-html-sink-allowlist",
            rel,
            idx + 1,
            `Unallowlisted 'dangerouslySetInnerHTML' in ${rel}`,
            "Use safe React JSX/DOM rendering instead of dangerouslySetInnerHTML outside allowlisted SVG diagram components.",
          );
        }
        const domSinkMatch = lineText.match(/\.(?:innerHTML|outerHTML)\s*=|\binsertAdjacentHTML\s*\(|\bdocument\.write\s*\(/);
        if (domSinkMatch) {
          addViolation(
            "chaldeas-web-html-sink-allowlist",
            rel,
            idx + 1,
            `Raw DOM HTML sink '${domSinkMatch[0]}' is forbidden in web/src/`,
            "Use safe React JSX/DOM APIs instead of direct HTML string injection.",
          );
        }
      });
    }
  }

  // 4) Structural Chaldeas security & build invariants
  const checkPattern = (rel, checks, remediation) => {
    const abs = path.join(repoRoot, rel);
    if (!fs.existsSync(abs) || !shouldCheck(rel)) return;
    const text = fs.readFileSync(abs, "utf8");
    for (const c of checks) {
      if (!c.re.test(text)) {
        addViolation("chaldeas-security-and-build-invariants", rel, 1, c.msg, remediation);
      }
    }
  };

  checkPattern(
    "build.gradle.kts",
    [
      { re: /JavaLanguageVersion\.of\(25\)/, msg: "build.gradle.kts must keep JavaLanguageVersion.of(25)" },
      { re: /options\.release\.set\(25\)/, msg: "build.gradle.kts must keep options.release.set(25)" },
    ],
    "Restore JDK 25 toolchain and release=25 settings in build.gradle.kts.",
  );

  checkPattern(
    "core/build.gradle.kts",
    [
      { re: /id\("dev\.yame"\)/, msg: 'core/build.gradle.kts must keep id("dev.yame") plugin' },
      { re: /target\.set\("java25"\)/, msg: 'core/build.gradle.kts must keep target.set("java25")' },
    ],
    "Restore YAME v0.3 Gradle plugin and java25 target configuration in core/build.gradle.kts.",
  );

  checkPattern(
    "server/build.gradle.kts",
    [
      { re: /mainClass\.set\("chaldeas\.server\.ChaldeasServer"\)/, msg: 'server/build.gradle.kts must keep mainClass.set("chaldeas.server.ChaldeasServer")' },
      { re: /register<Jar>\("fatJar"\)/, msg: 'server/build.gradle.kts must keep register<Jar>("fatJar")' },
    ],
    "Restore ChaldeasServer mainClass and fatJar task in server/build.gradle.kts.",
  );

  checkPattern(
    "server/src/main/java/chaldeas/server/LocalSecurityGuard.java",
    [
      { re: /MessageDigest\.isEqual\s*\(/, msg: "LocalSecurityGuard.java must use constant-time MessageDigest.isEqual for token comparison" },
      { re: /\bisHostAllowed\s*\(/, msg: "LocalSecurityGuard.java must keep isHostAllowed DNS-rebinding guard" },
      { re: /\bisOriginAllowed\s*\(/, msg: "LocalSecurityGuard.java must keep isOriginAllowed CSRF/CSWSH guard" },
    ],
    "Restore constant-time token verification and Host/Origin checks in LocalSecurityGuard.java.",
  );

  checkPattern(
    "host-adapters/src/main/java/chaldeas/adapters/ConfinedFileBridge.java",
    [
      { re: /resolveConfined\s*\(/, msg: "ConfinedFileBridge.java must enforce resolveConfined for file I/O" },
      { re: /\.toRealPath\s*\(\s*\)/, msg: "ConfinedFileBridge.java must canonicalize with toRealPath() to block symlink escapes" },
    ],
    "Restore toRealPath() symlink traversal confinement in ConfinedFileBridge.java.",
  );
}
