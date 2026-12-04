# Server Security, WatchService & Web Studio Rules

1. **Localhost Security (`LocalSecurityGuard`)**:
   - Keep `isHostAllowed` restricted strictly to loopback hosts (`localhost`, `127.0.0.1`, `[::1]`) to prevent DNS rebinding.
   - Keep `isOriginAllowed` validating against bound local origins (+ explicit `--dev-origin` only when supplied).
   - Validate `X-Chaldeas-Token` / WebSocket session tokens with constant-time `MessageDigest.isEqual` (never naive string comparison or optional bypass).

2. **WatchService & JSON-RPC Lifecycle**:
   - Ensure `WorkspaceFileWatcher` handles file events deterministically, excludes build/cache artifacts, and broadcasts without blocking Javalin request threads or corrupting concurrent WebSocket session sets.
   - When testing restricted HTTP headers (`Origin`, `Host`, `Sec-Fetch-Site`) in JVM oracle/integration tests, use raw `java.net.Socket` rather than `HttpURLConnection`.

3. **Web Studio (`web/`) XSS & Sink Discipline**:
   - Avoid raw HTML injection sinks (`dangerouslySetInnerHTML`, `.innerHTML`, `.outerHTML`, `insertAdjacentHTML`, `document.write`) in React components.
   - `dangerouslySetInnerHTML` is allowlisted ONLY in `web/src/components/MermaidBlock.tsx` and `web/src/components/D2Block.tsx` for SVG diagram surfaces (with strict sanitization/securityLevel settings); new usages elsewhere are blocked by `repo-guards.mjs`.
