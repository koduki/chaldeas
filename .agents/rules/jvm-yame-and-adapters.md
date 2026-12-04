# JVM (JDK 25), YAME v0.3 & Host Adapters Rules

1. **Pure `:core` vs Trusted `:host-adapters` Boundary**:
   - `:core` (`core/src/main/yame/`, compiled with `dev.yame` `--target=java25`) must express external side effects strictly via `@java_adapter` declarations in `HostBridge.yame` with explicit `effects(...)` signatures (`FsRead`, `FsWrite`, `Clock`).
   - Never introduce direct `java.io.*`, `java.nio.file.*`, `java.net.*`, or `io.javalin.*` calls inside pure YAME modules under `core/src/main/yame/`.

2. **Repository-Confined File I/O (`ConfinedFileBridge`)**:
   - All file and docs reads/writes must resolve through `ConfinedFileBridge.resolveConfined(repoRoot, targetPath)`, canonicalizing ancestors with `toRealPath()` to block symlink escapes and path traversal.
   - Keep `DocsBridge` and `ThemeCacheResolver` confined within their intended repository or `.chaldeas-cache` boundaries.

3. **Models as Code vs Layout Data Separation**:
   - Logical architecture definitions stay in `docs/architecture/workspace.dsl`, while manual Studio coordinates and edge waypoints stay in `workspace.json`.
   - Never pollute DSL source formatting or semantic models with presentation coordinate blobs.
