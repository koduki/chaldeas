package chaldeas.oracle;

import chaldeas.server.ChaldeasServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Clean-room spec-derived E2E & contract oracle test suite for MCP STDIO server,
 * path confinement, and HTTP/WebSocket LocalSecurityGuard boundaries.
 * Covers [AC-3], [AC-4], [AC-5], and [AC-6].
 */
class Phase3aMcpServerOracleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DSL_REL = "docs/architecture/workspace.dsl";
    private static final String JSON_REL = "docs/architecture/workspace.json";

    private static final Set<String> EXPECTED_MCP_TOOLS = Set.of(
        "validate_dsl",
        "inspect_workspace",
        "get_workspace_summary",
        "get_selection_context",
        "list_docs",
        "read_doc",
        "save_dsl",
        "save_doc"
    );

    // =========================================================================
    // [AC-3] MCP-STDIO-PROTOCOL-01: Official MCP JSON-RPC 2.0 STDIO handshake,
    //        exact 8 tools, pure JSON-RPC stdout, zero HTTP port binding
    // =========================================================================

    @Test
    @DisplayName("[AC-3] --mcp-stdio executes clean MCP JSON-RPC 2.0 handshake, exposes exact 8 tools, leaks zero stdout text, and binds no HTTP port")
    void ac3_mcpStdioHandshakeExactToolsPureJsonStdoutNoHttpBinding(@TempDir Path repoRoot) throws Exception {
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);
        boolean defaultPortFreeBefore = isPortAvailable(4173);

        JsonNode containersGraph = loadGraph(repoRoot, fixture.repoDsl, "Containers");
        String ngjCoreId = findNodeIdByName(containersGraph, "YAME Domain Core (:core)");

        try (McpStdioClient mcp = McpStdioClient.start(repoRoot)) {
            if (defaultPortFreeBefore) {
                assertTrue(isPortAvailable(4173),
                    "ChaldeasServer --mcp-stdio must NOT bind default HTTP port 4173");
            }

            // 1. initialize
            JsonNode initResp = mcp.request(1, "initialize", Map.of(
                "protocolVersion", "2025-03-26",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "chaldeas-oracle", "version", "1.0.0")
            ));
            assertNull(initResp.get("error"), "initialize must not return JSON-RPC error: " + initResp);
            JsonNode initResult = initResp.path("result");
            assertFalse(initResult.path("protocolVersion").asText("").isBlank(), "protocolVersion required");
            assertEquals("chaldeas", initResult.path("serverInfo").path("name").asText());
            assertEquals("0.1.0", initResult.path("serverInfo").path("version").asText());
            assertTrue(initResult.path("capabilities").has("tools"), "Server must advertise tools capability");

            // 2. notifications/initialized
            mcp.notify("notifications/initialized", Map.of());

            // 3. tools/list
            JsonNode listResp = mcp.request(2, "tools/list", Map.of());
            assertNull(listResp.get("error"), "tools/list must not return JSON-RPC error: " + listResp);
            JsonNode tools = listResp.path("result").path("tools");
            assertTrue(tools.isArray(), "tools/list result.tools must be an array");
            assertEquals(8, tools.size(), "Must expose exact 8 MCP tools");

            Set<String> actualNames = new java.util.HashSet<>();
            for (JsonNode tool : tools) {
                String name = tool.path("name").asText();
                actualNames.add(name);
                assertFalse(tool.path("description").asText("").isBlank(),
                    "Tool description must be non-blank for " + name);
                JsonNode schema = tool.path("inputSchema");
                assertEquals("object", schema.path("type").asText(),
                    "Tool inputSchema type must be object for " + name);
                assertTrue(schema.path("additionalProperties").isBoolean()
                    && !schema.path("additionalProperties").asBoolean(),
                    "Tool inputSchema must forbid additionalProperties for " + name);
            }
            assertEquals(EXPECTED_MCP_TOOLS, actualNames, "Exact 8 MCP tools mismatch");

            // 4. Invoke read/context tools
            JsonNode summaryPayload = mcp.callToolOk(3, "get_workspace_summary", Map.of());
            assertEquals("Chaldeas", summaryPayload.path("workspaceName").asText());
            assertEquals(5, summaryPayload.path("views").size());
            assertTrue(summaryPayload.path("viewLinks").size() >= 1);
            assertTrue(summaryPayload.path("elementLinks").size() >= 1);

            JsonNode contextPayload = mcp.callToolOk(4, "get_selection_context", Map.of(
                "viewKey", "Containers",
                "nodeIds", List.of(ngjCoreId),
                "edgeIds", List.of(),
                "includeAdrContent", true
            ));
            assertEquals("Containers", contextPayload.path("viewKey").asText());
            assertEquals(1, contextPayload.path("selectedNodes").size());
            assertTrue(contextPayload.path("dslExcerpts").size() >= 1);
            assertFalse(contextPayload.path("promptSummary").asText("").isBlank());

            JsonNode docsCatalog = mcp.callToolOk(5, "list_docs", Map.of());
            assertTrue(docsCatalog.path("specs").size() >= 1);
            assertTrue(docsCatalog.path("adrs").size() >= 1);

            JsonNode docPayload = mcp.callToolOk(6, "read_doc", Map.of(
                "path", "docs/adr/0001-single-jvm-ngj-architecture.md"
            ));
            assertEquals("docs/adr/0001-single-jvm-ngj-architecture.md", docPayload.path("path").asText());
            assertEquals("Accepted", docPayload.path("adr").path("status").asText());
            assertTrue(docPayload.path("content").asText().contains("ADR-0001"));

            mcp.closeAndAssertCleanExit();
        }
    }

    // =========================================================================
    // [AC-4] MCP-VALIDATE-AND-SAVE-01: validate_dsl & inspect_workspace do not
    //        write to disk; save_dsl rejects invalid DSL & preserves workspace.json
    // =========================================================================

    @Test
    @DisplayName("[AC-4] MCP validate_dsl, inspect_workspace, and save_dsl enforce in-memory safety and workspace.json preservation")
    void ac4_mcpValidateInspectAndSaveDslPreservesLayout(@TempDir Path repoRoot) throws Exception {
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        // Seed manual layout coordinates into workspace.json
        JsonNode containersGraph = loadGraph(repoRoot, fixture.repoDsl, "Containers");
        String firstNodeId = containersGraph.path("nodes").get(0).path("id").asText();
        unwrapOkString(invokeCoreService(
            "saveLayout",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(),
            "{\"viewKey\":\"Containers\",\"nodes\":[{\"id\":\"" + firstNodeId + "\",\"x\":345.0,\"y\":210.0}],\"edges\":[]}"
        ));

        byte[] initialDslBytes = Files.readAllBytes(fixture.repoDsl);
        byte[] initialJsonBytes = Files.readAllBytes(fixture.repoJson);

        try (McpStdioClient mcp = McpStdioClient.start(repoRoot)) {
            mcp.handshake(1);

            // 1. validate_dsl valid
            JsonNode validDslRes = mcp.callToolOk(10, "validate_dsl", Map.of("dsl", fixture.originalDsl));
            assertTrue(validDslRes.path("valid").asBoolean());
            assertEquals(5, validDslRes.path("viewCount").asInt());

            // 2. validate_dsl invalid -> tool succeeds (isError=false) with valid=false + parseError
            JsonNode invalidDslRes = mcp.callToolOk(11, "validate_dsl", Map.of("dsl", "workspace \"Bad\" { broken"));
            assertFalse(invalidDslRes.path("valid").asBoolean());
            assertFalse(invalidDslRes.path("parseError").asText("").isBlank());

            // 3. inspect_workspace on repo & candidate DSL
            JsonNode inspRepo = mcp.callToolOk(12, "inspect_workspace", Map.of());
            assertTrue(inspRepo.path("valid").asBoolean());
            assertEquals(inspRepo.path("violations").size(), inspRepo.path("summary").path("total").asInt());

            String candidateDsl = fixture.originalDsl.replace("Value records, enums", "Candidate records, enums");
            JsonNode inspCand = mcp.callToolOk(13, "inspect_workspace", Map.of("dsl", candidateDsl));
            assertTrue(inspCand.path("valid").asBoolean());

            assertArrayEquals(initialDslBytes, Files.readAllBytes(fixture.repoDsl),
                "validate_dsl and inspect_workspace must not write workspace.dsl");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "validate_dsl and inspect_workspace must not write workspace.json");

            // 4. save_dsl with invalid & empty DSL -> isError=true, disk untouched
            mcp.callToolErr(14, "save_dsl", Map.of("dsl", "workspace { broken_syntax"));
            mcp.callToolErr(15, "save_dsl", Map.of("dsl", "   \n  "));
            assertArrayEquals(initialDslBytes, Files.readAllBytes(fixture.repoDsl),
                "Rejected save_dsl must leave workspace.dsl untouched");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "Rejected save_dsl must leave workspace.json untouched");

            // 5. save_dsl with valid modified DSL -> updates workspace.dsl, preserves workspace.json byte-for-byte
            String updatedDsl = fixture.originalDsl.replace("Value records, enums", "MCP Saved value records, enums");
            mcp.callToolOk(16, "save_dsl", Map.of("dsl", updatedDsl, "viewKey", "CoreComponents"));

            assertEquals(updatedDsl, Files.readString(fixture.repoDsl, StandardCharsets.UTF_8),
                "Valid save_dsl must update workspace.dsl");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "Valid save_dsl must NEVER mutate workspace.json");

            mcp.closeAndAssertCleanExit();
        }
    }

    // =========================================================================
    // [AC-5] MCP-CONFINEMENT-01: read_doc & save_doc enforce ConfinedFileBridge
    //        and docs/**/*.md boundaries across traversal, symlinks, blank/NUL
    // =========================================================================

    @Test
    @DisplayName("[AC-5] MCP read_doc and save_doc enforce ConfinedFileBridge symlink confinement and docs/**/*.md boundaries")
    void ac5_mcpReadDocAndSaveDocConfinement(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Files.createDirectories(repoRoot);
        setupDogfoodRepo(repoRoot);

        Path outsideSecret = tempParent.resolve("outside-secret.md");
        Files.writeString(outsideSecret, "OUTSIDE_SECRET_SENTINEL", StandardCharsets.UTF_8);

        Path escapeSymlink = repoRoot.resolve("docs/specs/escape-link.md");
        Files.createSymbolicLink(escapeSymlink, outsideSecret);

        Path readme = repoRoot.resolve("README.md");
        Files.writeString(readme, "TOP_LEVEL_README_SENTINEL", StandardCharsets.UTF_8);

        try (McpStdioClient mcp = McpStdioClient.start(repoRoot)) {
            mcp.handshake(1);

            int reqId = 20;
            // Rejected read_doc attempts
            for (String badReadPath : List.of(
                "../outside-secret.md",
                outsideSecret.toAbsolutePath().toString(),
                "/etc/hosts",
                "README.md",
                "docs/bad.txt",
                "docs/specs/escape-link.md",
                "docs/specs/non-existent.md"
            )) {
                String errText = mcp.callToolErr(reqId++, "read_doc", Map.of("path", badReadPath));
                assertFalse(errText.contains("OUTSIDE_SECRET_SENTINEL"),
                    "Error response must not leak outside file contents");
                assertFalse(errText.contains("TOP_LEVEL_README_SENTINEL"),
                    "Error response must not leak README.md contents");
            }

            // Rejected save_doc attempts
            List<Map<String, Object>> badWrites = List.of(
                Map.of("path", "../outside-write.md", "content", "# Evil\n"),
                Map.of("path", outsideSecret.toAbsolutePath().toString(), "content", "# Evil\n"),
                Map.of("path", "README.md", "content", "# Evil Readme\n"),
                Map.of("path", "docs/bad.txt", "content", "# Wrong ext\n"),
                Map.of("path", "docs/specs/escape-link.md", "content", "# Symlink hijack\n"),
                Map.of("path", "docs/specs/blank.md", "content", "   \n\t "),
                Map.of("path", "docs/specs/nul.md", "content", "# Nul\nbody\u0000tail")
            );
            for (Map<String, Object> badWrite : badWrites) {
                mcp.callToolErr(reqId++, "save_doc", badWrite);
            }

            assertFalse(Files.exists(tempParent.resolve("outside-write.md")));
            assertEquals("OUTSIDE_SECRET_SENTINEL", Files.readString(outsideSecret, StandardCharsets.UTF_8));
            assertEquals("TOP_LEVEL_README_SENTINEL", Files.readString(readme, StandardCharsets.UTF_8));
            assertFalse(Files.exists(repoRoot.resolve("docs/bad.txt")));
            assertFalse(Files.exists(repoRoot.resolve("docs/specs/blank.md")));
            assertFalse(Files.exists(repoRoot.resolve("docs/specs/nul.md")));

            // Valid save_doc + subsequent read_doc round-trip
            String createdContent = "# MCP Created Spec\n\n:::c4-view{key=\"SystemContext\" theme=\"c4\"}\n";
            JsonNode saveRes = mcp.callToolOk(reqId++, "save_doc", Map.of(
                "path", "docs/specs/mcp-created.md",
                "content", createdContent
            ));
            assertEquals("docs/specs/mcp-created.md", saveRes.path("path").asText());
            assertEquals("MCP Created Spec", saveRes.path("title").asText());
            assertEquals(createdContent, Files.readString(repoRoot.resolve("docs/specs/mcp-created.md"), StandardCharsets.UTF_8));

            JsonNode readBack = mcp.callToolOk(reqId++, "read_doc", Map.of("path", "docs/specs/mcp-created.md"));
            assertEquals("MCP Created Spec", readBack.path("title").asText());
            assertEquals(createdContent, readBack.path("content").asText());

            mcp.closeAndAssertCleanExit();
        }
    }

    // =========================================================================
    // [AC-6] SERVER-REST-WS-SECURITY-01: REST & WS validation/context endpoints
    //        with LocalSecurityGuard (401 token, 403 Origin, raw Socket 403 Host)
    // =========================================================================

    @Test
    @DisplayName("[AC-6] HTTP REST /api/validate & /api/selection/context and WS dsl/validate & selection/context enforce LocalSecurityGuard")
    void ac6_httpRestAndWsSecurityAndBehavior(@TempDir Path repoRoot) throws Exception {
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        try (ChaldeasServer server = new ChaldeasServer(repoRoot, "127.0.0.1", 0, null, null)) {
            int port = server.start();
            String baseUrl = "http://127.0.0.1:" + port;
            HttpClient http = HttpClient.newHttpClient();

            // Bootstrap valid token
            HttpResponse<String> sessionResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/session")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, sessionResp.statusCode());
            String token = MAPPER.readTree(sessionResp.body()).path("token").asText();
            assertFalse(token.isBlank());

            // Obtain real nodeId in Containers view via /api/workspace
            HttpResponse<String> wsResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/workspace?viewKey=Containers"))
                    .header("X-Chaldeas-Token", token)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, wsResp.statusCode());
            JsonNode containersGraph = MAPPER.readTree(wsResp.body()).path("state").path("activeGraph");
            String ngjCoreId = findNodeIdByName(containersGraph, "YAME Domain Core (:core)");

            String validateBody = MAPPER.writeValueAsString(Map.of("dsl", fixture.originalDsl));
            String contextBody = MAPPER.writeValueAsString(Map.of(
                "viewKey", "Containers",
                "nodeIds", List.of(ngjCoreId),
                "edgeIds", List.of(),
                "includeAdrContent", true
            ));

            // 1. 401 on missing or invalid X-Chaldeas-Token
            for (String[] target : new String[][]{{"/api/validate", validateBody}, {"/api/selection/context", contextBody}}) {
                HttpResponse<String> missingTok = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + target[0]))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(target[1]))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertEquals(401, missingTok.statusCode(), "Missing token must return 401 for " + target[0]);

                HttpResponse<String> wrongTok = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + target[0]))
                        .header("X-Chaldeas-Token", "invalid-token-value")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(target[1]))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertEquals(401, wrongTok.statusCode(), "Wrong token must return 401 for " + target[0]);

                // 2. 403 on disallowed Origin
                HttpResponse<String> badOrigin = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + target[0]))
                        .header("X-Chaldeas-Token", token)
                        .header("Origin", "https://evil.example")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(target[1]))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertEquals(403, badOrigin.statusCode(), "Evil Origin must return 403 for " + target[0]);

                // 3. 403 on non-loopback Host via raw java.net.Socket (no HttpURLConnection!)
                String rawStatus = sendRawPostWithHost(port, target[0], "evil.example:" + port, token, target[1]);
                assertTrue(rawStatus.contains(" 403"),
                    "Non-loopback Host must return 403 for " + target[0] + ", got: " + rawStatus);
            }

            // 4. Valid POST /api/validate (valid + broken DSL)
            HttpResponse<String> validValidate = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/validate"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(validateBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, validValidate.statusCode());
            JsonNode validValidateJson = MAPPER.readTree(validValidate.body());
            assertTrue(validValidateJson.path("valid").asBoolean());
            assertEquals(5, validValidateJson.path("viewCount").asInt());

            HttpResponse<String> brokenValidate = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/validate"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"dsl\":\"workspace { broken\"}"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, brokenValidate.statusCode());
            JsonNode brokenValidateJson = MAPPER.readTree(brokenValidate.body());
            assertFalse(brokenValidateJson.path("valid").asBoolean());
            assertFalse(brokenValidateJson.path("parseError").asText("").isBlank());

            // 5. Valid POST /api/selection/context (200) and unknown viewKey (400)
            HttpResponse<String> ctxResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/selection/context"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(contextBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, ctxResp.statusCode());
            JsonNode ctxJson = MAPPER.readTree(ctxResp.body());
            assertEquals("Containers", ctxJson.path("viewKey").asText());
            assertEquals(1, ctxJson.path("selectedNodes").size());
            assertTrue(ctxJson.path("dslExcerpts").size() >= 1);
            assertFalse(ctxJson.path("promptSummary").asText("").isBlank());

            HttpResponse<String> badCtxResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/selection/context"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"viewKey\":\"UnknownView\",\"nodeIds\":[],\"edgeIds\":[]}"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(400, badCtxResp.statusCode(), "Unknown viewKey must return HTTP 400");

            // 6. WebSocket /ws?token=... JSON-RPC dsl/validate and selection/context
            BlockingQueue<String> incoming = new LinkedBlockingQueue<>();
            StringBuilder frameBuf = new StringBuilder();
            WebSocket ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?token=" + token), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        frameBuf.append(data);
                        if (last) {
                            incoming.offer(frameBuf.toString());
                            frameBuf.setLength(0);
                        }
                        webSocket.request(1);
                        return CompletableFuture.completedFuture(null);
                    }
                })
                .get(5, TimeUnit.SECONDS);

            String wsValidateReq = MAPPER.writeValueAsString(Map.of(
                "jsonrpc", "2.0",
                "id", 101,
                "method", "dsl/validate",
                "params", Map.of("dsl", fixture.originalDsl)
            ));
            ws.sendText(wsValidateReq, true).get(5, TimeUnit.SECONDS);
            JsonNode wsValidateReply = MAPPER.readTree(assertNotNullReply(incoming.poll(5, TimeUnit.SECONDS)));
            assertEquals(101, wsValidateReply.path("id").asInt());
            assertTrue(wsValidateReply.path("result").path("valid").asBoolean());
            assertEquals(5, wsValidateReply.path("result").path("viewCount").asInt());

            String wsCtxReq = MAPPER.writeValueAsString(Map.of(
                "jsonrpc", "2.0",
                "id", 102,
                "method", "selection/context",
                "params", Map.of(
                    "viewKey", "Containers",
                    "nodeIds", List.of(ngjCoreId),
                    "edgeIds", List.of(),
                    "includeAdrContent", false
                )
            ));
            ws.sendText(wsCtxReq, true).get(5, TimeUnit.SECONDS);
            JsonNode wsCtxReply = MAPPER.readTree(assertNotNullReply(incoming.poll(5, TimeUnit.SECONDS)));
            assertEquals(102, wsCtxReply.path("id").asInt());
            JsonNode wsCtxResult = wsCtxReply.path("result");
            assertEquals("Containers", wsCtxResult.path("viewKey").asText());
            assertEquals(1, wsCtxResult.path("selectedNodes").size());
            assertTrue(wsCtxResult.path("dslExcerpts").size() >= 1);

            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
        }
    }

    // =========================================================================
    // MCP STDIO Subprocess Harness
    // =========================================================================

    private static final class McpStdioClient implements AutoCloseable {
        private final Process process;
        private final BufferedWriter stdin;
        private final BufferedReader stdout;
        private final List<String> stderrLines = new CopyOnWriteArrayList<>();
        private final Thread stderrDrainThread;
        private boolean closed = false;

        private McpStdioClient(Process process) {
            this.process = process;
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            this.stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            this.stderrDrainThread = new Thread(() -> {
                try (BufferedReader err = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = err.readLine()) != null) {
                        stderrLines.add(line);
                    }
                } catch (IOException ignored) {
                    // Process closed
                }
            }, "mcp-stderr-drain");
            this.stderrDrainThread.setDaemon(true);
            this.stderrDrainThread.start();
        }

        static McpStdioClient start(Path repoRoot) throws IOException {
            String javaBin = ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            String classpath = System.getProperty("java.class.path");
            ProcessBuilder pb = new ProcessBuilder(
                javaBin,
                "-cp", classpath,
                "chaldeas.server.ChaldeasServer",
                "--repo", repoRoot.toString(),
                "--mcp-stdio"
            );
            Process proc = pb.start();
            return new McpStdioClient(proc);
        }

        void handshake(int startId) throws Exception {
            JsonNode init = request(startId, "initialize", Map.of(
                "protocolVersion", "2025-03-26",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "chaldeas-oracle", "version", "1.0.0")
            ));
            assertNull(init.get("error"), "initialize failed: " + init);
            notify("notifications/initialized", Map.of());
        }

        void notify(String method, Map<String, Object> params) throws Exception {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("jsonrpc", "2.0");
            msg.put("method", method);
            msg.put("params", params);
            stdin.write(MAPPER.writeValueAsString(msg));
            stdin.newLine();
            stdin.flush();
        }

        JsonNode request(int id, String method, Map<String, Object> params) throws Exception {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("jsonrpc", "2.0");
            msg.put("id", id);
            msg.put("method", method);
            msg.put("params", params);
            stdin.write(MAPPER.writeValueAsString(msg));
            stdin.newLine();
            stdin.flush();

            while (true) {
                String line = readStdoutLineWithTimeout();
                JsonNode parsed = parsePureJsonRpcLine(line);
                if (parsed.has("id") && parsed.get("id").asInt(-1) == id) {
                    return parsed;
                }
            }
        }

        JsonNode callToolOk(int id, String toolName, Map<String, Object> args) throws Exception {
            JsonNode resp = request(id, "tools/call", Map.of("name", toolName, "arguments", args));
            assertNull(resp.get("error"), toolName + " returned JSON-RPC error: " + resp);
            JsonNode result = resp.path("result");
            if (result.has("isError")) {
                assertTrue(result.get("isError").isBoolean(), "isError must be boolean");
                assertFalse(result.get("isError").asBoolean(), toolName + " expected isError=false, got: " + result);
            }
            JsonNode content = result.path("content");
            assertTrue(content.isArray() && content.size() >= 1, toolName + " missing content[]");
            assertEquals("text", content.get(0).path("type").asText());
            String text = content.get(0).path("text").asText();
            JsonNode payload = MAPPER.readTree(text);
            assertTrue(result.path("structuredContent").isObject(),
                toolName + " must include structuredContent object on success");
            assertEquals(payload, result.path("structuredContent"),
                toolName + " TextContent JSON and structuredContent must match");
            return payload;
        }

        String callToolErr(int id, String toolName, Map<String, Object> args) throws Exception {
            JsonNode resp = request(id, "tools/call", Map.of("name", toolName, "arguments", args));
            assertNull(resp.get("error"), toolName + " should return CallToolResult isError=true rather than JSON-RPC error: " + resp);
            JsonNode result = resp.path("result");
            assertTrue(result.path("isError").asBoolean(false),
                toolName + " expected isError=true, got: " + result);
            JsonNode content = result.path("content");
            assertTrue(content.isArray() && content.size() >= 1, toolName + " error missing content[]");
            String text = content.get(0).path("text").asText();
            JsonNode errJson = MAPPER.readTree(text);
            assertFalse(errJson.path("error").asText("").isBlank(),
                toolName + " error payload must contain non-blank error field: " + text);
            return text;
        }

        private String readStdoutLineWithTimeout() throws Exception {
            CompletableFuture<String> lineFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return stdout.readLine();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            String line = lineFuture.get(15, TimeUnit.SECONDS);
            assertNotNull(line, "Unexpected EOF on MCP stdout; stderr:\n" + String.join("\n", stderrLines));
            return line;
        }

        private JsonNode parsePureJsonRpcLine(String line) {
            try {
                JsonNode node = MAPPER.readTree(line);
                assertTrue(node.isObject(), "Every MCP stdout line must be a JSON object, got: " + line);
                assertEquals("2.0", node.path("jsonrpc").asText(),
                    "Every MCP stdout line must be JSON-RPC 2.0, got: " + line);
                return node;
            } catch (Exception e) {
                return fail("Non-JSON-RPC line leaked to MCP stdout: '" + line + "'; stderr:\n"
                    + String.join("\n", stderrLines), e);
            }
        }

        void closeAndAssertCleanExit() throws Exception {
            if (closed) return;
            closed = true;
            stdin.close();
            // Drain any remaining stdout lines and verify zero non-JSON-RPC garbage
            CompletableFuture<Void> drainFuture = CompletableFuture.runAsync(() -> {
                try {
                    String trailing;
                    while ((trailing = stdout.readLine()) != null) {
                        parsePureJsonRpcLine(trailing);
                    }
                } catch (IOException ignored) {
                    // Closed
                }
            });
            drainFuture.get(10, TimeUnit.SECONDS);
            boolean exited = process.waitFor(10, TimeUnit.SECONDS);
            assertTrue(exited, "MCP process did not exit cleanly after stdin EOF; stderr:\n" + String.join("\n", stderrLines));
            assertEquals(0, process.exitValue(), "MCP process exit code != 0; stderr:\n" + String.join("\n", stderrLines));
        }

        @Override
        public void close() throws Exception {
            if (!closed) {
                closed = true;
                try {
                    stdin.close();
                } catch (IOException ignored) {
                    // Best-effort close
                }
                if (!process.waitFor(3, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            }
            stderrDrainThread.join(1000);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private record FixtureRepo(Path repoDsl, Path repoJson, String originalDsl) {}

    private static FixtureRepo setupDogfoodRepo(Path repoRoot) throws Exception {
        Path dogfoodDsl = resolveRepoFile("docs/architecture/workspace.dsl");
        String originalDsl = Files.readString(dogfoodDsl, StandardCharsets.UTF_8);
        Path dogfoodTheme = resolveRepoFile("docs/architecture/themes/cloud-icons.json");
        Path dogfoodAdr1 = resolveRepoFile("docs/adr/0001-single-jvm-ngj-architecture.md");

        Path repoDsl = repoRoot.resolve(DSL_REL);
        Files.createDirectories(repoDsl.getParent());
        Files.writeString(repoDsl, originalDsl, StandardCharsets.UTF_8);

        Path repoJson = repoRoot.resolve(JSON_REL);
        Files.writeString(repoJson, "{}\n", StandardCharsets.UTF_8);

        Path repoTheme = repoRoot.resolve("docs/architecture/themes/cloud-icons.json");
        Files.createDirectories(repoTheme.getParent());
        Files.copy(dogfoodTheme, repoTheme);

        Path adr1 = repoRoot.resolve("docs/adr/0001-single-jvm-ngj-architecture.md");
        Files.createDirectories(adr1.getParent());
        Files.copy(dogfoodAdr1, adr1);

        Path overview = repoRoot.resolve("docs/specs/01-overview.md");
        Files.createDirectories(overview.getParent());
        Files.writeString(overview, """
            # System Overview

            :::c4-view{key="SystemContext" theme="c4"}

            :::c4-view{key="Containers" theme="c4"}
            """, StandardCharsets.UTF_8);

        return new FixtureRepo(repoDsl, repoJson, originalDsl);
    }

    private static Path resolveRepoFile(String rel) {
        Path direct = Path.of(rel).toAbsolutePath().normalize();
        if (Files.exists(direct)) return direct;
        Path fromSubmodule = Path.of("..", rel).toAbsolutePath().normalize();
        if (Files.exists(fromSubmodule)) return fromSubmodule;
        fail("Unable to locate fixture file: " + rel);
        return direct;
    }

    private static JsonNode loadGraph(Path repoRoot, Path repoDsl, String viewKey) throws Exception {
        String loadedRaw = unwrapOkString(invokeCoreService(
            "loadWorkspace",
            new Class<?>[]{String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, repoDsl.toString(), Optional.of(viewKey)
        ));
        return MAPPER.readTree(loadedRaw).path("state").path("activeGraph");
    }

    private static Object invokeCoreService(String fnName, Class<?>[] paramTypes, Object... args) throws Exception {
        Class<?> fnClass = Class.forName("chaldeas.core.service." + fnName + "$Fn");
        Method m = fnClass.getMethod("invoke", paramTypes);
        return m.invoke(null, args);
    }

    private static String unwrapOkString(Object res) {
        assertInstanceOf(Map.Entry.class, res);
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Ok", entry.getKey(), "Expected Ok, got Err: " + entry.getValue());
        return entry.getValue().toString();
    }

    private static String findNodeIdByName(JsonNode graph, String name) {
        for (JsonNode n : graph.path("nodes")) {
            if (name.equals(n.path("name").asText())) return n.path("id").asText();
        }
        fail("Node not found: " + name);
        return "";
    }

    private static boolean isPortAvailable(int port) {
        try (ServerSocket ignored = new ServerSocket(port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String sendRawPostWithHost(
        int port,
        String path,
        String hostHeader,
        String token,
        String body
    ) throws Exception {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        String rawRequest = "POST " + path + " HTTP/1.1\r\n"
            + "Host: " + hostHeader + "\r\n"
            + "X-Chaldeas-Token: " + token + "\r\n"
            + "Content-Type: application/json\r\n"
            + "Content-Length: " + bodyBytes.length + "\r\n"
            + "Connection: close\r\n\r\n"
            + body;
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = reader.readLine();
            assertNotNull(statusLine, "Expected HTTP response status line over raw Socket");
            return statusLine;
        }
    }

    private static String assertNotNullReply(String msg) {
        assertNotNull(msg, "Expected WebSocket JSON-RPC reply before timeout");
        return msg;
    }
}
