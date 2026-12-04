# AGENTS.md — Chaldeas Repository Map & Invariants

> Single entry map shared by **Google Antigravity (`agy`)** and **OpenAI Codex**. Keep this file concise (<= 90 lines); detailed domain guides live under `docs/` and `.agents/rules/`.

## 1. Repository Map (Progressive Disclosure)
- Product overview & architecture: `README.md`
- Normative specs & architecture: `docs/requirements.md`, `docs/specs/01-overview.md`, `docs/specs/phase1-design.md`, `docs/specs/phase2-design.md`, `docs/adr/`, `docs/architecture/workspace.dsl`
- Modules: `:host-adapters` (`host-adapters/src/main/java/chaldeas/adapters/`), `:core` (YAME v0.3 `core/src/main/yame/`), `:server` (`server/src/main/java/chaldeas/server/`), `web/` (React 19 + TypeScript + Vite)
- End-to-end autonomous workflow (`/ship`): `.agents/skills/ship/SKILL.md` (configured by `.agents/ship.config.json`, Core locked by `.agents/karakuri.lock.json` from `koduki/karakuri-harness`)
- Tiered custom subagents (`.agents/agents/*.md`): `ship-recon` (`flash`), `ship-architect` (`pro`), `oracle-test-author` (`pro`), `ship-implementer` (`standard`: `flash` / `complex`: `inherit`), `ship-verifier` (`flash`), `ship-reviewer` (`pro`)
- Non-ignorable deterministic guards & staged boundary lock: `scripts/guards/run-all-guards.mjs` (`repo-guards.mjs` plugin), `.agents/skills/ship/scripts/check-staged-boundaries.mjs` (wired in `.githooks/pre-commit`)

## 2. Hard Boundaries (AI Must Never Modify Without Explicit Human Approval in S2)
- Secret/signing files (NEVER unlockable): `.env*`, `*.keystore`, `*.jks`, `*.p12`
- CI/CD & Karakuri harness Core controls: `.github/workflows/**`, `.githooks/**`, `scripts/guards/**`, `.agents/hooks.json`, `.agents/ship.config.json`, `.agents/karakuri.lock.json`, `.agents/agents/**`, `.agents/agent-overlays/**`, `.agents/skills/ship/**`, `gradle/wrapper/gradle-wrapper.properties`
- Approved feature contracts (locked automatically after `/ship` S2 approval): `docs/requirements.md`, `docs/adr/**`, `docs/specs/**/spec.md`
- Clean-room spec-derived oracle tests (authored in separate agent process during `S3a_ORACLE_TEST_GEN`, hard-locked during implementation): `tests/oracle/**`, `server/src/test/java/chaldeas/oracle/**`, `core/src/test/java/chaldeas/oracle/**`, `*.oracle.test.cjs`, `*OracleTest.java`, `*_oracle.py`
- Never delete, `@Disabled`, `@Ignore`, `.skip`, or weaken existing tests, and never add suppression directives (`eslint-disable`, `@ts-ignore`, `# noqa`, new `@SuppressWarnings`).

## 3. Fast Local Verification Commands
1. Non-ignorable guards: `node scripts/guards/run-all-guards.mjs`
2. Clean-room oracle suites: `node scripts/guards/run-oracle-tests.mjs`
3. Harness & script syntax checks: `bash -n .githooks/pre-commit scripts/*.sh`
4. Harness & repo guard tests: `node --test tests/chaldeas-guards.test.cjs`
5. Backend / Frontend builds (when JDK 25 + `koduki/yame` and pnpm are present): `./gradlew check` and `pnpm --dir web run build`

## 4. Truthfulness Invariant
- Host Node/guard checks do **NOT** prove JDK 25 + YAME v0.3 Gradle compilation (`./gradlew check`) or React/Vite frontend builds (`pnpm --dir web run build`). Always record unexecuted JVM/YAME/Vite checks explicitly as `NOT RUN`.

## Code Review Rules
- Flag any escape from `ConfinedFileBridge.resolveConfined` (`toRealPath()` symlink confinement) or direct `java.io`/`java.nio.file`/`java.net`/`io.javalin` access inside `core/src/main/yame/` outside `HostBridge.yame`.
- Flag any weakening of `LocalSecurityGuard` (`isHostAllowed`, `isOriginAllowed`, `MessageDigest.isEqual` token check) or Web Studio XSS sinks (`dangerouslySetInnerHTML` outside allowlisted `MermaidBlock.tsx`/`D2Block.tsx`).
- Flag any change mixing `workspace.dsl` logical model state into `workspace.json` layout coordinates or breaking `:server` fatJar / JDK 25 target invariants.
- Focus strictly on P0/P1 defects; do not repeat checks already enforced deterministically by `node scripts/guards/run-all-guards.mjs`.
