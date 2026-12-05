package chaldeas.server;

import chaldeas.adapters.McpServerAdapter;
import chaldeas.adapters.McpToolExecutor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;
import io.javalin.http.HttpStatus;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsContext;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Single-JVM Chaldeas Local Server (JDK 25 + NGJ v0.3 :core + Structurizr :host-adapters).
 * Serves REST + WebSocket JSON-RPC 2.0 APIs, watches {@code docs/architecture/}, delivers the Web Studio SPA,
 * and supports {@code --mcp-stdio} headless MCP JSON-RPC 2.0 STDIO server mode.
 */
public final class ChaldeasServer implements AutoCloseable {

    private static final String DEFAULT_DSL_REL = "docs/architecture/workspace.dsl";
    private static final String DEFAULT_JSON_REL = "docs/architecture/workspace.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path repoRoot;
    private final String dslRelPath;
    private final String jsonRelPath;
    private final String host;
    private final int requestedPort;
    private final Path staticDir;
    private final String devOrigin;
    private final NgjCoreInvoker coreInvoker;
    private final Map<String, WsContext> wsSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<WsContext, Object> wsSendLocks = new ConcurrentHashMap<>();
    private final AcpSessionManager acpSessionManager;

    private LocalSecurityGuard securityGuard;
    private WorkspaceFileWatcher fileWatcher;
    private Javalin app;
    private int boundPort;

    public ChaldeasServer(Path repoRoot, String host, int port, Path staticDir, String devOrigin) {
        this(repoRoot, DEFAULT_DSL_REL, DEFAULT_JSON_REL, host, port, staticDir, devOrigin);
    }

    public ChaldeasServer(
        Path repoRoot,
        String dslRelPath,
        String jsonRelPath,
        String host,
        int port,
        Path staticDir,
        String devOrigin
    ) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.dslRelPath = (dslRelPath != null && !dslRelPath.isBlank()) ? dslRelPath : DEFAULT_DSL_REL;
        this.jsonRelPath = (jsonRelPath != null && !jsonRelPath.isBlank()) ? jsonRelPath : DEFAULT_JSON_REL;
        this.host = host;
        this.requestedPort = port;
        this.staticDir = staticDir;
        this.devOrigin = devOrigin;
        this.coreInvoker = new NgjCoreInvoker(this.repoRoot, this.dslRelPath, this.jsonRelPath);
        this.acpSessionManager = new AcpSessionManager(this.repoRoot, this.coreInvoker, this::broadcastWsJson);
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
        app.exception(JsonProcessingException.class, (e, ctx) ->
            ctx.status(HttpStatus.BAD_REQUEST)
                .contentType("application/json; charset=utf-8")
                .result("{\"error\":\"Invalid JSON request body\"}")
        );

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
                "dslPath", dslRelPath,
                "jsonPath", jsonRelPath
            ));
        });

        app.get("/api/workspace", ctx -> {
            Optional<String> viewKey = Optional.ofNullable(ctx.queryParam("viewKey"));
            sendCoreJson(ctx, coreInvoker.loadWorkspace(viewKey));
        });

        app.post("/api/preview", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String dsl = body != null ? body.path("dsl").asText("") : "";
            Optional<String> viewKey = optionalText(body, "viewKey");
            sendCoreJson(ctx, coreInvoker.previewDsl(dsl, viewKey));
        });

        app.post("/api/validate", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String dsl = body != null ? body.path("dsl").asText("") : "";
            sendCoreJson(ctx, coreInvoker.validateDsl(dsl));
        });

        app.post("/api/selection/context", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            sendCoreJson(ctx, handleSelectionContextJson(body));
        });

        app.put("/api/dsl", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String dsl = body != null ? body.path("dsl").asText("") : "";
            Optional<String> viewKey = optionalText(body, "viewKey");
            if (fileWatcher != null) {
                fileWatcher.markSelfWrite("workspace.dsl");
            }
            sendCoreJson(ctx, coreInvoker.saveDslAndPreview(dsl, viewKey));
        });

        app.put("/api/layout", this::handleSaveLayout);
        app.post("/api/layout", this::handleSaveLayout);

        app.post("/api/layout/reset", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String viewKey = body != null ? body.path("viewKey").asText("") : "";
            markSelfWrite("workspace.json");
            sendCoreJson(ctx, coreInvoker.resetLayout(viewKey));
        });

        app.get("/api/docs", ctx -> sendCoreJson(ctx, coreInvoker.loadDocsCatalog()));

        app.get("/api/docs/content", ctx -> {
            String path = Optional.ofNullable(ctx.queryParam("path")).orElse("");
            sendCoreJson(ctx, coreInvoker.loadDoc(path));
        });

        app.put("/api/docs/content", ctx -> {
            JsonNode body = MAPPER.readTree(ctx.body());
            String path = body != null ? body.path("path").asText("") : "";
            String content = body != null ? body.path("content").asText("") : "";
            markSelfWrite(path);
            sendCoreJson(ctx, coreInvoker.saveDoc(path, content));
        });

        // Phase 3b: ACP Agent Integration, Staged Diff Review & ADR Draft Engine
        app.get("/api/acp/agents", ctx -> ctx.json(Map.of("agents", acpSessionManager.listAgents())));

        app.post("/api/acp/session", ctx -> {
            JsonNode body = parseJsonOrEmpty(ctx.body());
            String presetId = body.path("presetId").asText("custom");
            String command = body.path("command").asText("");
            List<String> args = readStringList(body, "args");
            try {
                AcpSessionManager.SessionStartResult res = acpSessionManager.startSession(presetId, command, args);
                ctx.status(HttpStatus.OK).json(res);
            } catch (IllegalArgumentException e) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", e.getMessage()));
            } catch (RuntimeException e) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of(
                    "error", e.getMessage() != null ? e.getMessage() : "Failed to start ACP session"
                ));
            }
        });

        app.post("/api/acp/prompt", ctx -> {
            JsonNode body = parseJsonOrEmpty(ctx.body());
            String sessionId = body.path("sessionId").asText("");
            String prompt = body.path("prompt").asText("");
            String viewKey = body.path("viewKey").asText("");
            List<String> selectedElementIds = readStringList(body, "selectedElementIds");
            List<String> selectedEdgeIds = readStringList(body, "selectedEdgeIds");
            try {
                AcpSessionManager.PromptResult res = acpSessionManager.sendPrompt(
                    sessionId,
                    prompt,
                    viewKey,
                    selectedElementIds,
                    selectedEdgeIds
                );
                ctx.status(HttpStatus.OK).json(res);
            } catch (IllegalStateException | IllegalArgumentException e) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", e.getMessage()));
            } catch (RuntimeException e) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of(
                    "error", e.getMessage() != null ? e.getMessage() : "ACP prompt execution failed"
                ));
            }
        });

        app.post("/api/acp/cancel", ctx -> {
            JsonNode body = parseJsonOrEmpty(ctx.body());
            String sessionId = body.path("sessionId").asText("");
            AcpSessionManager.CancelResult res = acpSessionManager.cancelPrompt(sessionId);
            ctx.status(HttpStatus.OK).json(res);
        });

        app.get("/api/diffs", ctx -> ctx.json(Map.of("diffs", acpSessionManager.listDiffs())));

        app.post("/api/diffs/{id}/approve", ctx -> {
            String diffId = ctx.pathParam("id");
            JsonNode body = parseJsonOrEmpty(ctx.body());
            Optional<String> viewKey = optionalText(body, "viewKey");
            AcpSessionManager.DiffResolutionOutcome outcome = acpSessionManager.approveDiff(
                diffId,
                viewKey,
                this::markSelfWrite
            );
            ctx.contentType("application/json; charset=utf-8");
            if (!outcome.found()) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of(
                    "approved", false,
                    "status", "NotFound",
                    "error", outcome.jsonOrError()
                ));
                return;
            }
            if (outcome.ok()) {
                ctx.status(HttpStatus.OK).result(outcome.jsonOrError());
                return;
            }
            String err = outcome.jsonOrError() != null ? outcome.jsonOrError() : "Diff approval rejected";
            HttpStatus status = isPathConfinementError(err) ? HttpStatus.FORBIDDEN : HttpStatus.BAD_REQUEST;
            ctx.status(status).json(Map.of(
                "approved", false,
                "status", "Rejected",
                "targetPath", outcome.targetPath() != null ? outcome.targetPath() : "",
                "error", err
            ));
        });

        app.post("/api/diffs/{id}/reject", ctx -> {
            String diffId = ctx.pathParam("id");
            JsonNode body = parseJsonOrEmpty(ctx.body());
            String reason = body.path("reason").asText("");
            AcpSessionManager.DiffResolutionOutcome outcome = acpSessionManager.rejectDiff(diffId, reason);
            if (!outcome.found()) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of(
                    "rejected", false,
                    "status", "NotFound",
                    "error", outcome.jsonOrError()
                ));
                return;
            }
            sendCoreJson(ctx, new NgjCoreInvoker.CoreResult(outcome.ok(), outcome.jsonOrError()));
        });

        app.post("/api/adr/draft", ctx -> {
            JsonNode body = parseJsonOrEmpty(ctx.body());
            String title = body.path("title").asText("");
            String contextSummary = body.path("contextSummary").asText("");
            String decisionSummary = body.path("decisionSummary").asText("");
            String consequencesSummary = body.path("consequencesSummary").asText("");
            boolean stageAsDiff = body.path("stageAsDiff").asBoolean(false);
            NgjCoreInvoker.CoreResult res = acpSessionManager.createAdrDraft(
                title,
                contextSummary,
                decisionSummary,
                consequencesSummary,
                stageAsDiff
            );
            sendCoreJson(ctx, res);
        });
    }

    private void handleSaveLayout(Context ctx) {
        markSelfWrite("workspace.json");
        sendCoreJson(ctx, coreInvoker.saveLayout(ctx.body()));
    }

    private void markSelfWrite(String pathOrFileName) {
        if (fileWatcher != null && pathOrFileName != null && !pathOrFileName.isBlank()) {
            fileWatcher.markSelfWrite(pathOrFileName);
        }
    }

    private static JsonNode parseJsonOrEmpty(String rawBody) throws JsonProcessingException {
        if (rawBody == null || rawBody.isBlank()) {
            return MAPPER.createObjectNode();
        }
        JsonNode parsed = MAPPER.readTree(rawBody);
        return parsed != null ? parsed : MAPPER.createObjectNode();
    }

    private static List<String> readStringList(JsonNode body, String field) {
        List<String> list = new ArrayList<>();
        if (body != null && body.has(field) && body.get(field).isArray()) {
            for (JsonNode item : body.get(field)) {
                if (item != null && !item.isNull()) {
                    list.add(item.asText(""));
                }
            }
        }
        return list;
    }

    private void registerWebSocketRoute() {
        app.addHttpHandler(HandlerType.WEBSOCKET_BEFORE_UPGRADE, "/ws", ctx -> {
            if (!securityGuard.isHostAllowed(ctx.host())) {
                ctx.status(HttpStatus.FORBIDDEN).result("Forbidden host header");
                ctx.skipRemainingHandlers();
                return;
            }
            if (!securityGuard.isOriginAllowed(ctx.header("Origin"))) {
                ctx.status(HttpStatus.FORBIDDEN).result("Forbidden Origin");
                ctx.skipRemainingHandlers();
                return;
            }
            if (!securityGuard.isTokenValid(ctx.queryParam("token"))) {
                ctx.status(HttpStatus.UNAUTHORIZED).result("Unauthorized WebSocket connection");
                ctx.skipRemainingHandlers();
            }
        });

        app.ws("/ws", ws -> {
            ws.onConnect(ctx -> {
                String hostHeader = ctx.host();
                String origin = ctx.header("Origin");
                String token = ctx.queryParam("token");
                if (!securityGuard.isHostAllowed(hostHeader)
                    || !securityGuard.isOriginAllowed(origin)
                    || !securityGuard.isTokenValid(token)) {
                    ctx.closeSession(1008, "Unauthorized WebSocket connection");
                    return;
                }
                wsSendLocks.putIfAbsent(ctx, new Object());
                wsSessions.put(ctx.sessionId(), ctx);
            });
            ws.onClose(ctx -> {
                wsSessions.remove(ctx.sessionId());
                wsSendLocks.remove(ctx);
            });
            ws.onError(ctx -> {
                wsSessions.remove(ctx.sessionId());
                wsSendLocks.remove(ctx);
            });
            ws.onMessage(ctx -> {
                String response = handleJsonRpc(ctx.message());
                if (response != null) {
                    sendWsSerialized(ctx, response);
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
                case "dsl/validate" -> coreInvoker.validateDsl(params.path("dsl").asText(""));
                case "selection/context" -> handleSelectionContextJson(params);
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

    private NgjCoreInvoker.CoreResult handleSelectionContextJson(JsonNode body) throws IOException {
        ObjectNode reqNode = MAPPER.createObjectNode();
        reqNode.put("viewKey", body != null ? body.path("viewKey").asText("") : "");
        ArrayNode nodeIds = reqNode.putArray("nodeIds");
        if (body != null && body.has("nodeIds") && body.get("nodeIds").isArray()) {
            for (JsonNode n : body.get("nodeIds")) {
                if (n != null && !n.isNull()) {
                    nodeIds.add(n.asText(""));
                }
            }
        }
        ArrayNode edgeIds = reqNode.putArray("edgeIds");
        if (body != null && body.has("edgeIds") && body.get("edgeIds").isArray()) {
            for (JsonNode e : body.get("edgeIds")) {
                if (e != null && !e.isNull()) {
                    edgeIds.add(e.asText(""));
                }
            }
        }
        boolean includeAdrContent = body != null
            && body.has("includeAdrContent")
            && !body.get("includeAdrContent").isNull()
            && body.get("includeAdrContent").asBoolean(false);
        reqNode.put("includeAdrContent", includeAdrContent);

        Optional<String> candidateDsl = Optional.empty();
        if (body != null && body.has("dsl") && !body.get("dsl").isNull()) {
            candidateDsl = Optional.of(body.get("dsl").asText(""));
        }
        String reqJson = MAPPER.writeValueAsString(reqNode);
        return coreInvoker.getSelectionContext(reqJson, candidateDsl);
    }

    private void broadcastExternalChange(String fileName) {
        try {
            ObjectNode notif = MAPPER.createObjectNode();
            notif.put("jsonrpc", "2.0");
            notif.put("method", "workspace/changed");
            ObjectNode params = notif.putObject("params");
            params.put("file", fileName);
            params.put("timestamp", System.currentTimeMillis());
            broadcastWsJson(MAPPER.writeValueAsString(notif));
        } catch (Exception ignored) {
        }
    }

    private void broadcastWsJson(String payload) {
        if (payload == null) {
            return;
        }
        for (WsContext session : wsSessions.values()) {
            try {
                sendWsSerialized(session, payload);
            } catch (Exception ignored) {
                // Best-effort broadcast; closed sessions are evicted in onClose/onError
            }
        }
    }

    private void sendWsSerialized(WsContext ctx, String payload) {
        if (ctx == null || payload == null || !ctx.session.isOpen()) {
            return;
        }
        Object lock = wsSendLocks.computeIfAbsent(ctx, _ -> new Object());
        synchronized (lock) {
            if (ctx.session.isOpen()) {
                ctx.send(payload);
            }
        }
    }

    private static void sendCoreJson(Context ctx, NgjCoreInvoker.CoreResult result) {
        ctx.contentType("application/json; charset=utf-8");
        if (result.ok()) {
            ctx.status(HttpStatus.OK).result(result.value());
        } else {
            String msg = result.value() != null ? result.value() : "";
            boolean securityErr = isPathConfinementError(msg);
            ctx.status(securityErr ? HttpStatus.FORBIDDEN : HttpStatus.BAD_REQUEST).json(Map.of("error", msg));
        }
    }

    private static boolean isPathConfinementError(String msg) {
        return msg.contains("E_DOC_PATH_TRAVERSAL")
            || msg.contains("E_DOC_PATH_ABSOLUTE")
            || msg.contains("E_DOC_PATH_SCOPE")
            || msg.contains("E_DOC_PATH_EXTENSION")
            || msg.contains("E_DOC_PATH_NUL")
            || msg.contains("parent directory traversal")
            || msg.contains("repository-relative")
            || msg.contains("confined")
            || msg.contains("escapes")
            || msg.contains("must be relative");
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

    private static McpToolExecutor createMcpToolExecutor(NgjCoreInvoker invoker) {
        return new McpToolExecutor() {
            @Override
            public ToolCallOutcome validateDsl(String dsl) {
                return toOutcome(invoker.validateDsl(dsl));
            }

            @Override
            public ToolCallOutcome inspectWorkspace(Optional<String> candidateDsl) {
                return toOutcome(invoker.inspectWorkspace(candidateDsl));
            }

            @Override
            public ToolCallOutcome getWorkspaceSummary() {
                return toOutcome(invoker.getWorkspaceSummary());
            }

            @Override
            public ToolCallOutcome getSelectionContext(
                String viewKey,
                List<String> nodeIds,
                List<String> edgeIds,
                boolean includeAdrContent
            ) {
                try {
                    ObjectNode reqNode = MAPPER.createObjectNode();
                    reqNode.put("viewKey", viewKey != null ? viewKey : "");
                    ArrayNode nodesArr = reqNode.putArray("nodeIds");
                    if (nodeIds != null) {
                        for (String id : nodeIds) {
                            if (id != null) {
                                nodesArr.add(id);
                            }
                        }
                    }
                    ArrayNode edgesArr = reqNode.putArray("edgeIds");
                    if (edgeIds != null) {
                        for (String id : edgeIds) {
                            if (id != null) {
                                edgesArr.add(id);
                            }
                        }
                    }
                    reqNode.put("includeAdrContent", includeAdrContent);
                    String reqJson = MAPPER.writeValueAsString(reqNode);
                    return toOutcome(invoker.getSelectionContext(reqJson, Optional.empty()));
                } catch (IOException e) {
                    return new ToolCallOutcome(false, "Failed to encode selection context request: " + e.getMessage());
                }
            }

            @Override
            public ToolCallOutcome listDocs() {
                return toOutcome(invoker.loadDocsCatalog());
            }

            @Override
            public ToolCallOutcome readDoc(String path) {
                return toOutcome(invoker.loadDoc(path));
            }

            @Override
            public ToolCallOutcome saveDsl(String dsl, Optional<String> viewKey) {
                return toOutcome(invoker.saveDslAndPreview(dsl, viewKey));
            }

            @Override
            public ToolCallOutcome saveDoc(String path, String content) {
                return toOutcome(invoker.saveDoc(path, content));
            }
        };
    }

    private static McpToolExecutor.ToolCallOutcome toOutcome(NgjCoreInvoker.CoreResult result) {
        return new McpToolExecutor.ToolCallOutcome(result.ok(), result.value());
    }

    private static void runMcpStdio(
        Path repo,
        String dslRel,
        String jsonRel,
        InputStream rawIn,
        PrintStream mcpStdout
    ) {
        NgjCoreInvoker invoker = new NgjCoreInvoker(repo, dslRel, jsonRel);
        McpToolExecutor executor = createMcpToolExecutor(invoker);
        StdioEofDrainGate drainGate = new StdioEofDrainGate();
        McpServerAdapter adapter = McpServerAdapter.startStdio(
            executor,
            drainGate.wrapInput(rawIn),
            drainGate.wrapOutput(mcpStdout)
        );
        Runtime.getRuntime().addShutdownHook(new Thread(adapter::close, "chaldeas-mcp-shutdown"));
    }

    /**
     * Delays propagating stdin EOF to {@code StdioServerTransportProvider} (which sets {@code isClosing = true}
     * and suppresses subsequent outbound writes in MCP SDK 2.1.0) until every newline-delimited inbound
     * JSON-RPC request has flushed its matching response to {@code mcpStdout}.
     */
    private static final class StdioEofDrainGate {
        private static final long MAX_DRAIN_NANOS = TimeUnit.SECONDS.toNanos(15);

        private final Object lock = new Object();
        private final Map<String, Integer> pendingRequestIds = new HashMap<>();

        void onInboundLine(byte[] lineBytes) {
            if (lineBytes.length == 0) {
                return;
            }
            try {
                JsonNode msg = MAPPER.readTree(lineBytes);
                if (msg != null && msg.isObject() && msg.has("method") && msg.has("id") && !msg.get("id").isNull()) {
                    String idKey = msg.get("id").toString();
                    synchronized (lock) {
                        pendingRequestIds.merge(idKey, 1, Integer::sum);
                    }
                }
            } catch (IOException ignored) {
                // Malformed lines are handled by the MCP transport directly.
            }
        }

        void onOutboundLine(byte[] lineBytes) {
            if (lineBytes.length == 0) {
                return;
            }
            try {
                JsonNode msg = MAPPER.readTree(lineBytes);
                if (msg != null && msg.isObject() && msg.has("id") && !msg.get("id").isNull()
                    && (msg.has("result") || msg.has("error"))) {
                    String idKey = msg.get("id").toString();
                    synchronized (lock) {
                        Integer count = pendingRequestIds.get(idKey);
                        if (count != null) {
                            if (count <= 1) {
                                pendingRequestIds.remove(idKey);
                            } else {
                                pendingRequestIds.put(idKey, count - 1);
                            }
                            if (pendingRequestIds.isEmpty()) {
                                lock.notifyAll();
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
                // Ignore non-JSON lines.
            }
        }

        void awaitPendingResponses() {
            long deadline = System.nanoTime() + MAX_DRAIN_NANOS;
            synchronized (lock) {
                while (!pendingRequestIds.isEmpty()) {
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        break;
                    }
                    long millis = remainingNanos / 1_000_000L;
                    int nanos = (int) (remainingNanos % 1_000_000L);
                    try {
                        lock.wait(millis, nanos);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        InputStream wrapInput(InputStream rawIn) {
            return new FilterInputStream(rawIn) {
                private final ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(256);

                @Override
                public int read() throws IOException {
                    int b = super.read();
                    if (b == -1) {
                        awaitPendingResponses();
                        return -1;
                    }
                    recordByte(b);
                    return b;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n == -1) {
                        awaitPendingResponses();
                        return -1;
                    }
                    for (int i = 0; i < n; i++) {
                        recordByte(b[off + i] & 0xFF);
                    }
                    return n;
                }

                private void recordByte(int b) {
                    if (b == '\n') {
                        if (lineBuf.size() > 0) {
                            onInboundLine(lineBuf.toByteArray());
                            lineBuf.reset();
                        }
                    } else if (b != '\r') {
                        lineBuf.write(b);
                    }
                }
            };
        }

        OutputStream wrapOutput(PrintStream mcpStdout) {
            return new OutputStream() {
                private final ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(512);

                @Override
                public synchronized void write(int b) throws IOException {
                    mcpStdout.write(b);
                    recordByte(b & 0xFF);
                }

                @Override
                public synchronized void write(byte[] b, int off, int len) throws IOException {
                    mcpStdout.write(b, off, len);
                    for (int i = 0; i < len; i++) {
                        recordByte(b[off + i] & 0xFF);
                    }
                }

                @Override
                public synchronized void flush() throws IOException {
                    mcpStdout.flush();
                }

                @Override
                public synchronized void close() throws IOException {
                    mcpStdout.flush();
                }

                private void recordByte(int b) {
                    if (b == '\n') {
                        mcpStdout.flush();
                        if (lineBuf.size() > 0) {
                            onOutboundLine(lineBuf.toByteArray());
                            lineBuf.reset();
                        }
                    } else if (b != '\r') {
                        lineBuf.write(b);
                    }
                }
            };
        }
    }

    @Override
    public void close() {
        acpSessionManager.close();
        if (fileWatcher != null) {
            fileWatcher.close();
        }
        if (app != null) {
            app.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        Path repo = Path.of(".").toAbsolutePath().normalize();
        String dslRel = DEFAULT_DSL_REL;
        String jsonRel = DEFAULT_JSON_REL;
        String host = "127.0.0.1";
        int port = 4173;
        Path staticDir = null;
        String devOrigin = System.getenv("CHALDEAS_DEV_ORIGIN");
        boolean mcpStdio = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--repo" -> {
                    if (i + 1 < args.length) repo = Path.of(args[++i]).toAbsolutePath().normalize();
                }
                case "--dsl" -> {
                    if (i + 1 < args.length) dslRel = args[++i];
                }
                case "--json" -> {
                    if (i + 1 < args.length) jsonRel = args[++i];
                }
                case "--mcp-stdio" -> mcpStdio = true;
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

        if (mcpStdio) {
            System.setProperty("org.slf4j.simpleLogger.logFile", "System.err");
            PrintStream mcpStdout = System.out;
            System.setOut(System.err);
            runMcpStdio(repo, dslRel, jsonRel, System.in, mcpStdout);
            return;
        }

        if (staticDir == null) {
            Path candidate = repo.resolve("web/dist");
            if (Files.isDirectory(candidate)) {
                staticDir = candidate;
            }
        }

        ChaldeasServer server = new ChaldeasServer(repo, dslRel, jsonRel, host, port, staticDir, devOrigin);
        int actualPort = server.start();
        System.out.println("Chaldeas server listening at http://" + host + ":" + actualPort
            + " (repo=" + repo + ", runtime=JDK " + Runtime.version().feature() + " + YAME v0.3)");
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
    }
}
