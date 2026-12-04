# Living Documentation, Karakuri Core & CI Rules

1. **Living Documentation Alignment**:
   - Keep `docs/specs/*.md`, `docs/adr/*.md`, and `docs/architecture/workspace.dsl` consistent with architectural changes (`:::c4-view` embeds and bidirectional ADR links).
   - Approved contracts under `docs/requirements.md`, `docs/adr/`, and `docs/specs/<slug>/spec.md` lock after `/ship` S2 approval.

2. **Karakuri Core Immutability**:
   - Core harness files tracked in `.agents/karakuri.lock.json` must NEVER be edited locally in Chaldeas (`karakuri-core-integrity` blocks drift).
   - Contribute Core improvements upstream in `koduki/karakuri-harness` and update Chaldeas via `karakuri sync`.
   - Repository-specific rules belong strictly in Overlay files (`AGENTS.md`, `.agents/ship.config.json`, `.agents/rules/`, `.agents/agent-overlays/`, `scripts/guards/repo-guards.mjs`).

3. **Truthfulness Invariant & Single-JVM Build Parity**:
   - Maintain JDK 25 (`JavaLanguageVersion.of(25)`, `options.release.set(25)`), `dev.yame` (`target.set("java25")`), and `:server` `fatJar` (`chaldeas.server.ChaldeasServer`).
   - Host guard/Node runs NEVER substitute for `./gradlew check` (requires JDK 25 + published `koduki/yame`) or `pnpm --dir web run build`. Always report unexecuted JVM/YAME/Vite checks as `NOT RUN`.
