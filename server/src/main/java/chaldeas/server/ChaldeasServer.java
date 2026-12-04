package chaldeas.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single-JVM Chaldeas Local Server (JDK 25 + NGJ v0.3 :core + Structurizr :host-adapters).
 * Serves REST + WebSocket JSON-RPC 2.0 APIs, watches {@code docs/architecture/}, and delivers the Web Studio SPA.
 */
public final class ChaldeasServer implements AutoCloseable {

    private static final String DEFAULT_DSL_REL = "docs/architecture/workspace.dsl";
    private static final String DEFAULT_JSON_REL = "docs/architecture/workspace.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path repoRoot;
    private final String host;
    private final int requestedPort;
    private final Path staticDir;
    private final String devOrigin;
    private final NgjCoreInvoker coreInvoker;
    private final Map<String, WsContext> wsSessions = new ConcurrentHashMap<>();

    private LocalSecurityGuard securityGuard;
    private WorkspaceFileWatcher fileWatcher;
    private Javalin app;
    private int boundPort;

    public ChaldeasServer(Path repoRoot, String host, int port, Path staticDir, String devOrigin) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.host = host;
        this.requestedPort = port;
        this.staticDir = staticDir;
        this.devOrigin = devOrigin;
        this.coreInvoker = new NgjCoreInvoker(this.repoRoot, DEFAULT_DSL_REL, DEFAULT_JSON_REL);
    }

    public int start() throws IOException {
        // Pre-initialize guard for requested port; updated if port == 0 after bind
        this.securityGuard = new LocalSecurityGuard(requestedPort, devOrigin);

        this.app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            if (staticDir != null && Files.isDirectory(staticDir)) {
                config.staticFiles.add(sf -> {
                    sf.directory = staticDir.toAbsolutePath().toString();
                    sf.location = Location.EXTERNAL;
                });
                Path indexHtml = staticDir.resolve("index.html");
                if (Files.isRegularFile(indexHtml)) {
                    config.spaRoot.addFile("/", indexHtml.toAbsolutePath().toString(), Location.EXTERNAL);
                }
            }
        });

        registerHttpRoutes();
        registerWebSocketRoute();

        app.start(host, requestedPort);
        this.boundPort = app.port();
        if (requestedPort == 0) {
            this.securityGuard = new LocalSecurityGuard(this.boundPort, devOrigin);
        }

        Path docsDir = repoRoot.resolve("docs");
        this.fileWatcher = new WorkspaceFileWatcher(
            repoRoot,
            docsDir,
            this::broadcastExternalChange
        );
        this.fileWatcher.start();
        return this.boundPort;
    }

    public int port() {
        return boundPort;
    }

    public String sessionToken() {
        return securityGuard.sessionToken();
    }

    private void registerHttpRoutes() {
        app.before("/api/*", ctx -> {
            if (!securityGuard.isHostAllowed(ctx.host())) {
                ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Forbidden host header"));
                ctx.skipRemainingHandlers();
                return;
            }
            String origin = ctx.header("Origin");
            if (!securityGuard.isOriginAllowed(origin)) {
                ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Forbidden Origin"));
                ctx.skipRemainingHandlers();
                return;
            }
            if (origin != null && !origin.isBlank()) {
                ctx.header("Access-Control-Allow-Origin", origin);
                ctx.header("Vary", "Origin");
                ctx.header("Access-Control-Allow-Headers", "Content-Type, X-Chaldeas-Token");
                ctx.header("Access-Control-Allow-Methods", "GET, POST, PUT, OPTIONS");
            }
            if ("OPTIONS".equalsIgnoreCase(ctx.method().name())) {
                ctx.status(HttpStatus.NO_CONTENT);
                ctx.skipRemainingHandlers();
                return;
            }
            String path = ctx.path();
            if (!path.equals("/api/health") && !path.equals("/api/session")) {
                if (!securityGuard.isTokenValid(ctx.header("X-Chaldeas-Token"))) {
                    ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Missing or invalid X-Chaldeas-Token"));
                    ctx.skipRemainingHandlers();
                }
            }
        });

        app.get("/api/health", ctx -> ctx.json(Map.of(
            "status", "ok",
            "runtime", "JDK " + Runtime.version().feature() + " + NGJ v0.3",
            "repo", repoRoot.getFileName() != null ? repoRoot.getFileName().toString() : repoRoot.toString()
        )));

        app.get("/api/session", ctx -> {
            String fetchSite = ctx.header("Sec-Fetch-Site");
            if (fetchSite != null && !fetchSite.equals("same-origin") && !fetchSite.equals("none")
                && (devOrigin == null || devOrigin.isBlank())) {
                ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Cross-site session bootstrap rejected"));
                return;
            }
            ctx.json(Map.of(
                "token", securityGuard.sessionToken(),
                "repoName", repoRoot.getFileName() != null ? repoRoot.getFileName().toString() : "workspace",
                "dslPath", DEFAULT_DSL_REL,
                "jsonPath", DEFAULT_JSON_REL
            ));
        });

        app.get("/api/workspace", ctx -> {
            Optional<String> viewKey = Optional.ofNullable(ctx.queryParam("viewKey"));
            sendCoreJson(ctx, coreInvoker.loadWorkspace(viewKey));
        });

        app.post("/api/preview", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String dsl = body.path("dsl").asText("");
            Optional<String> viewKey = optionalText(body, "viewKey");
            sendCoreJson(ctx, coreInvoker.previewDsl(dsl, viewKey));
        });

        app.put("/api/dsl", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String dsl = body.path("dsl").asText("");
            Optional<String> viewKey = optionalText(body, "viewKey");
            if (fileWatcher != null) {
                fileWatcher.markSelfWrite("workspace.dsl");
            }
            sendCoreJson(ctx, coreInvoker.saveDslAndPreview(dsl, viewKey));
        });

        app.put("/api/layout", ctx -> {
            if (fileWatcher != null) {
                fileWatcher.markSelfWrite("workspace.json");
            }
            sendCoreJson(ctx, coreInvoker.saveLayout(ctx.body()));
        });

        app.post("/api/layout/reset", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String viewKey = body.path("viewKey").asText("");
            if (fileWatcher != null) {
                fileWatcher.markSelfWrite("workspace.json");
            }
            sendCoreJson(ctx, coreInvoker.resetLayout(viewKey));
        });

        app.get("/api/docs", ctx -> sendCoreJson(ctx, coreInvoker.loadDocsCatalog()));

        app.get("/api/docs/content", ctx -> {
            String path = Optional.ofNullable(ctx.queryParam("path")).orElse("");
            sendCoreJson(ctx, coreInvoker.loadDoc(path));
        });

        app.put("/api/docs/content", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String path = body.path("path").asText("");
            String content = body.path("content").asText("");
            if (fileWatcher != null) {
                fileWatcher.markSelfWrite(path);
            }
            sendCoreJson(ctx, coreInvoker.saveDoc(path, content));
        });
    }

    private void registerWebSocketRoute() {
        app.ws("/ws", ws -> {
            ws.onConnect(ctx -> {
                String origin = ctx.header("Origin");
                String token = ctx.queryParam("token");
                if (!securityGuard.isOriginAllowed(origin) || !securityGuard.isTokenValid(token)) {
                    ctx.closeSession(1008, "Unauthorized WebSocket connection");
                    return;
                }
                wsSessions.put(ctx.sessionId(), ctx);
            });
            ws.onClose(ctx -> wsSessions.remove(ctx.sessionId()));
            ws.onError(ctx -> wsSessions.remove(ctx.sessionId()));
            ws.onMessage(ctx -> {
                String response = handleJsonRpc(ctx.message());
                if (response != null) {
                    ctx.send(response);
                }
            });
        });
    }

    String handleJsonRpc(String rawMessage) {
        JsonNode idNode = null;
        try {
            JsonNode req = MAPPER.readTree(rawMessage);
            idNode = req.get("id");
            String method = req.path("method").asText("");
            JsonNode params = req.path("params");

            NgjCoreInvoker.CoreResult result = switch (method) {
                case "workspace/load" -> coreInvoker.loadWorkspace(optionalText(params, "viewKey"));
                case "dsl/preview" -> coreInvoker.previewDsl(
                    params.path("dsl").asText(""),
                    optionalText(params, "viewKey")
                );
                case "dsl/save" -> {
                    if (fileWatcher != null) {
                        fileWatcher.markSelfWrite("workspace.dsl");
                    }
                    yield coreInvoker.saveDslAndPreview(
                        params.path("dsl").asText(""),
                        optionalText(params, "viewKey")
                    );
                }
                case "layout/save" -> {
                    if (fileWatcher != null) {
                        fileWatcher.markSelfWrite("workspace.json");
                    }
                    yield coreInvoker.saveLayout(MAPPER.writeValueAsString(params));
                }
                case "layout/reset" -> {
                    if (fileWatcher != null) {
                        fileWatcher.markSelfWrite("workspace.json");
                    }
                    yield coreInvoker.resetLayout(params.path("viewKey").asText(""));
                }
                case "docs/catalog" -> coreInvoker.loadDocsCatalog();
                case "docs/load" -> coreInvoker.loadDoc(params.path("path").asText(""));
                case "docs/save" -> {
                    String path = params.path("path").asText("");
                    if (fileWatcher != null) {
                        fileWatcher.markSelfWrite(path);
                    }
                    yield coreInvoker.saveDoc(path, params.path("content").asText(""));
                }
                default -> new NgjCoreInvoker.CoreResult(false, "Method not found: " + method);
            };

            if (result.ok()) {
                return buildRpcSuccess(idNode, MAPPER.readTree(result.value()));
            }
            return buildRpcError(idNode, -32000, result.value());
        } catch (Exception e) {
            return buildRpcError(idNode, -32603, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private void broadcastExternalChange(String fileName) {
        try {
            ObjectNode notif = MAPPER.createObjectNode();
            notif.put("jsonrpc", "2.0");
            notif.put("method", "workspace/changed");
            ObjectNode params = notif.putObject("params");
            params.put("file", fileName);
            params.put("timestamp", System.currentTimeMillis());
            String payload = MAPPER.writeValueAsString(notif);
            for (WsContext session : wsSessions.values()) {
                if (session.session.isOpen()) {
                    session.send(payload);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void sendCoreJson(Context ctx, NgjCoreInvoker.CoreResult result) {
        ctx.contentType("application/json; charset=utf-8");
        if (result.ok()) {
            ctx.status(HttpStatus.OK).result(result.value());
        } else {
            String msg = result.value() != null ? result.value() : "";
            boolean securityErr = msg.contains("confined") || msg.contains("escapes") || msg.contains("must be relative");
            ctx.status(securityErr ? HttpStatus.FORBIDDEN : HttpStatus.BAD_REQUEST).json(Map.of("error", msg));
        }
    }

    private static Optional<String> optionalText(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return Optional.empty();
        }
        String text = node.get(field).asText("");
        return text.isBlank() ? Optional.empty() : Optional.of(text);
    }

    private static String buildRpcSuccess(JsonNode idNode, JsonNode resultNode) throws IOException {
        ObjectNode resp = MAPPER.createObjectNode();
        resp.put("jsonrpc", "2.0");
        if (idNode != null) {
            resp.set("id", idNode);
        } else {
            resp.putNull("id");
        }
        resp.set("result", resultNode);
        return MAPPER.writeValueAsString(resp);
    }

    private static String buildRpcError(JsonNode idNode, int code, String message) {
        try {
            ObjectNode resp = MAPPER.createObjectNode();
            resp.put("jsonrpc", "2.0");
            if (idNode != null) {
                resp.set("id", idNode);
            } else {
                resp.putNull("id");
            }
            ObjectNode err = resp.putObject("error");
            err.put("code", code);
            err.put("message", message != null ? message : "Unknown error");
            return MAPPER.writeValueAsString(resp);
        } catch (Exception e) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"Serialization failure\"}}";
        }
    }

    @Override
    public void close() {
        if (fileWatcher != null) {
            fileWatcher.close();
        }
        if (app != null) {
            app.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        Path repo = Path.of(".").toAbsolutePath().normalize();
        String host = "127.0.0.1";
        int port = 4173;
        Path staticDir = null;
        String devOrigin = System.getenv("CHALDEAS_DEV_ORIGIN");

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--repo" -> {
                    if (i + 1 < args.length) repo = Path.of(args[++i]).toAbsolutePath().normalize();
                }
                case "--host" -> {
                    if (i + 1 < args.length) host = args[++i];
                }
                case "--port" -> {
                    if (i + 1 < args.length) port = Integer.parseInt(args[++i]);
                }
                case "--static-dir" -> {
                    if (i + 1 < args.length) staticDir = Path.of(args[++i]).toAbsolutePath().normalize();
                }
                case "--dev-origin" -> {
                    if (i + 1 < args.length) devOrigin = args[++i];
                }
                default -> {}
            }
        }

        if (staticDir == null) {
            Path candidate = repo.resolve("web/dist");
            if (Files.isDirectory(candidate)) {
                staticDir = candidate;
            }
        }

        ChaldeasServer server = new ChaldeasServer(repo, host, port, staticDir, devOrigin);
        int actualPort = server.start();
        System.out.println("Chaldeas server listening at http://" + host + ":" + actualPort
            + " (repo=" + repo + ", runtime=JDK " + Runtime.version().feature() + " + YAME v0.3)");
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
    }
}
