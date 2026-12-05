package chaldeas.oracle;

import chaldeas.server.ChaldeasServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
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
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Clean-room spec-derived E2E & contract oracle test suite for Phase 3b:
 * ACP SDK adapter confinement & safe staging, AcpSessionManager HTTP/REST routes,
 * concurrent WebSocket streaming serialization, and LocalSecurityGuard boundaries.
 * Covers [AC-3], [AC-4], [AC-5], and [AC-6].
 */
class Phase3bAcpAndDiffOracleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DSL_REL = "docs/architecture/workspace.dsl";
    private static final String JSON_REL = "docs/architecture/workspace.json";

    // =========================================================================
    // [AC-3] ACP-SDK-CONFINEMENT-01: AcpAgentPreset, AcpEventListener,
    //        StagedDiffProposal, and AcpClientAdapter confinement & safe staging
    // =========================================================================

    @Test
    @DisplayName("[AC-3] AcpClientAdapter advertises terminal=false, confines fs/read_text_file, and stages fs/write_text_file without touching disk")
    void ac3_acpClientAdapterConfinementAndSafeStaging(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Files.createDirectories(repoRoot);
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        Path outsideSecret = tempParent.resolve("outside-secret.md");
        Files.writeString(outsideSecret, "OUTSIDE_SECRET_SENTINEL", StandardCharsets.UTF_8);
        Path symlinkEscape = repoRoot.resolve("docs/specs/escape-link.md");
        Files.createSymbolicLink(symlinkEscape, outsideSecret);

        byte[] dslBefore = Files.readAllBytes(fixture.repoDsl);
        byte[] jsonBefore = Files.readAllBytes(fixture.repoJson);

        // 1. Verify contract classes & records exist via reflection
        Class<?> presetClass = loadRequiredClass("chaldeas.adapters.AcpAgentPreset");
        assertTrue(presetClass.isRecord(), "AcpAgentPreset must be an immutable record");
        Set<String> presetComponents = recordComponentNames(presetClass);
        for (String field : List.of("id", "label", "command", "args", "description")) {
            assertTrue(presetComponents.contains(field), "AcpAgentPreset missing component: " + field);
        }

        List<Object> builtInPresets = extractBuiltInPresets(presetClass);
        Set<String> presetIds = new HashSet<>();
        for (Object p : builtInPresets) {
            presetIds.add(String.valueOf(presetClass.getMethod("id").invoke(p)));
        }
        for (String expectedId : List.of("codex", "claude-code", "gemini", "custom")) {
            assertTrue(presetIds.contains(expectedId),
                "AcpAgentPreset must provide built-in preset '" + expectedId + "', found: " + presetIds);
        }

        Class<?> listenerClass = loadRequiredClass("chaldeas.adapters.AcpEventListener");
        assertTrue(listenerClass.isInterface(), "AcpEventListener must be an interface");
        Set<String> listenerMethods = new HashSet<>();
        for (Method m : listenerClass.getMethods()) {
            listenerMethods.add(m.getName());
        }
        for (String methodName : List.of("onChunk", "onStatus", "onDiffProposed", "onError")) {
            assertTrue(listenerMethods.contains(methodName),
                "AcpEventListener must declare " + methodName);
        }

        Class<?> proposalClass = loadRequiredClass("chaldeas.adapters.StagedDiffProposal");
        Set<String> proposalAccessors = memberOrRecordNames(proposalClass);
        for (String field : List.of(
            "id", "targetPath", "targetKind", "originalContent", "proposedContent",
            "unifiedDiff", "addedLines", "removedLines", "status"
        )) {
            assertTrue(proposalAccessors.contains(field),
                "StagedDiffProposal must expose " + field);
        }

        Class<?> adapterClass = loadRequiredClass("chaldeas.adapters.AcpClientAdapter");
        assertTrue(AutoCloseable.class.isAssignableFrom(adapterClass),
            "AcpClientAdapter must implement AutoCloseable");

        // 2. Wire AcpClientAdapter to local MockAcpAgent subprocess and verify runtime behavior
        Path traceFile = tempParent.resolve("acp-adapter-trace.log");
        List<String> mockCmd = buildMockAgentCommand(traceFile);
        Object customPreset = constructPreset(
            presetClass,
            "custom",
            "Mock ACP Agent",
            mockCmd.get(0),
            mockCmd.subList(1, mockCmd.size()),
            "Local clean-room mock ACP STDIO agent"
        );

        List<String> chunkEvents = new CopyOnWriteArrayList<>();
        List<String> statusEvents = new CopyOnWriteArrayList<>();
        List<Object> proposedDiffs = new CopyOnWriteArrayList<>();
        List<String> errorEvents = new CopyOnWriteArrayList<>();

        Object listenerProxy = Proxy.newProxyInstance(
            listenerClass.getClassLoader(),
            new Class<?>[]{listenerClass},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "onChunk" -> chunkEvents.add(args == null ? "" : List.of(args).toString());
                    case "onStatus" -> statusEvents.add(args == null ? "" : List.of(args).toString());
                    case "onDiffProposed" -> {
                        if (args != null && args.length > 0) {
                            proposedDiffs.add(args[0]);
                        }
                    }
                    case "onError" -> errorEvents.add(args == null ? "" : List.of(args).toString());
                    default -> {
                    }
                }
                return null;
            }
        );

        try (AutoCloseable adapter = openAdapterReflectively(adapterClass, repoRoot, customPreset, listenerProxy, mockCmd)) {
            String sessionId = ensureSessionStarted(adapterClass, adapter);
            sendPromptReflectively(adapterClass, adapter, sessionId, "read-and-propose-dsl");
        }

        String trace = Files.exists(traceFile) ? Files.readString(traceFile, StandardCharsets.UTF_8) : "";
        assertTrue(trace.contains("terminal=false"),
            "AcpClientAdapter initialize must advertise clientCapabilities.terminal=false; trace:\n" + trace);
        assertTrue(trace.contains("read_valid_ok=true"),
            "AcpClientAdapter must serve confined fs/read_text_file for workspace.dsl; trace:\n" + trace);
        assertTrue(trace.contains("read_traversal_blocked=true"),
            "AcpClientAdapter must reject .. traversal in fs/read_text_file; trace:\n" + trace);
        assertTrue(trace.contains("read_symlink_blocked=true"),
            "AcpClientAdapter must reject symlink escape in fs/read_text_file; trace:\n" + trace);
        assertTrue(trace.contains("write_dsl_acked=true"),
            "AcpClientAdapter must acknowledge intercepted fs/write_text_file; trace:\n" + trace);
        assertFalse(trace.contains("OUTSIDE_SECRET_SENTINEL"),
            "Confined read error must never leak outside secret content");

        assertTrue(proposedDiffs.size() >= 1,
            "listener.onDiffProposed must be invoked for intercepted fs/write_text_file");
        Object firstProposal = proposedDiffs.get(0);
        String targetPath = String.valueOf(readAccessor(firstProposal, "targetPath"));
        String targetKind = String.valueOf(readAccessor(firstProposal, "targetKind"));
        String unifiedDiff = String.valueOf(readAccessor(firstProposal, "unifiedDiff"));
        assertEquals(DSL_REL, targetPath);
        assertEquals("dsl", targetKind.toLowerCase());
        assertTrue(unifiedDiff.contains("@@") && unifiedDiff.contains("+"),
            "StagedDiffProposal must contain unified diff hunk");

        assertFalse(chunkEvents.isEmpty() && statusEvents.isEmpty(),
            "Expected ACP chunk or status callbacks; errors=" + errorEvents);

        assertArrayEquals(dslBefore, Files.readAllBytes(fixture.repoDsl),
            "Intercepted fs/write_text_file must NEVER modify workspace.dsl on disk");
        assertArrayEquals(jsonBefore, Files.readAllBytes(fixture.repoJson),
            "Intercepted fs/write_text_file must NEVER modify workspace.json on disk");
    }

    // =========================================================================
    // [AC-4] SERVER-ACP-REST-01: AcpSessionManager, NgjCoreInvoker wrappers,
    //        and HTTP REST lifecycle (/api/acp/*, /api/diffs/*, /api/adr/draft)
    // =========================================================================

    @Test
    @DisplayName("[AC-4] ChaldeasServer exposes ACP, Diff staging/approve/reject, and ADR draft REST routes routed through AcpSessionManager and NgjCoreInvoker")
    void ac4_serverAcpRestDiffLifecycleAndAdrDraft(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Files.createDirectories(repoRoot);
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        // Verify NgjCoreInvoker new wrappers and AcpSessionManager class exist
        Class<?> invokerClass = loadRequiredClass("chaldeas.server.NgjCoreInvoker");
        Set<String> invokerMethods = new HashSet<>();
        for (Method m : invokerClass.getMethods()) {
            invokerMethods.add(m.getName());
        }
        for (String methodName : List.of("previewDiff", "approveDslDiff", "approveDocDiff", "rejectDiff", "createAdrDraft")) {
            assertTrue(invokerMethods.contains(methodName),
                "NgjCoreInvoker must declare typed wrapper: " + methodName);
        }
        loadRequiredClass("chaldeas.server.AcpSessionManager");

        Path outsideSecret = tempParent.resolve("outside-secret.md");
        Files.writeString(outsideSecret, "OUTSIDE_SECRET_SENTINEL", StandardCharsets.UTF_8);
        Files.createSymbolicLink(repoRoot.resolve("docs/specs/escape-link.md"), outsideSecret);

        try (ChaldeasServer server = new ChaldeasServer(repoRoot, "127.0.0.1", 0, null, null)) {
            int port = server.start();
            String baseUrl = "http://127.0.0.1:" + port;
            HttpClient http = HttpClient.newHttpClient();
            String token = fetchSessionToken(http, baseUrl);

            // Seed manual layout coordinates in workspace.json via /api/layout
            HttpResponse<String> wsGraphResp = authedGet(http, baseUrl + "/api/workspace?viewKey=Containers", token);
            assertEquals(200, wsGraphResp.statusCode());
            String firstNodeId = MAPPER.readTree(wsGraphResp.body())
                .path("state").path("activeGraph").path("nodes").get(0).path("id").asText();
            HttpResponse<String> layoutSaveResp = authedPost(
                http,
                baseUrl + "/api/layout",
                token,
                "{\"viewKey\":\"Containers\",\"nodes\":[{\"id\":\"" + firstNodeId + "\",\"x\":610.0,\"y\":290.0}],\"edges\":[]}"
            );
            assertEquals(200, layoutSaveResp.statusCode());

            byte[] initialDslBytes = Files.readAllBytes(fixture.repoDsl);
            byte[] initialJsonBytes = Files.readAllBytes(fixture.repoJson);

            // 1. GET /api/acp/agents
            HttpResponse<String> agentsResp = authedGet(http, baseUrl + "/api/acp/agents", token);
            assertEquals(200, agentsResp.statusCode(), "GET /api/acp/agents must return 200");
            JsonNode agentsList = unwrapArray(MAPPER.readTree(agentsResp.body()), "agents", "presets");
            Set<String> agentIds = new HashSet<>();
            for (JsonNode a : agentsList) {
                agentIds.add(a.path("id").asText());
            }
            for (String expected : List.of("codex", "claude-code", "gemini", "custom")) {
                assertTrue(agentIds.contains(expected), "Missing ACP preset: " + expected);
            }

            // 2. GET /api/diffs initially empty
            HttpResponse<String> initialDiffsResp = authedGet(http, baseUrl + "/api/diffs", token);
            assertEquals(200, initialDiffsResp.statusCode(), "GET /api/diffs must return 200");
            assertEquals(0, unwrapArray(MAPPER.readTree(initialDiffsResp.body()), "diffs", "items").size());

            // 3. Connect session to MockAcpAgent via POST /api/acp/session
            Path traceFile = tempParent.resolve("server-acp-trace.log");
            List<String> mockCmd = buildMockAgentCommand(traceFile);
            String sessionBody = MAPPER.writeValueAsString(Map.of(
                "presetId", "custom",
                "command", mockCmd.get(0),
                "args", mockCmd.subList(1, mockCmd.size())
            ));
            HttpResponse<String> startSessionResp = authedPost(http, baseUrl + "/api/acp/session", token, sessionBody);
            assertTrue(startSessionResp.statusCode() == 200 || startSessionResp.statusCode() == 201,
                "POST /api/acp/session must succeed, got: " + startSessionResp.statusCode() + " " + startSessionResp.body());
            String sessionId = MAPPER.readTree(startSessionResp.body()).path("sessionId").asText();
            assertFalse(sessionId.isBlank(), "sessionId must be returned");

            // 4. Send prompt proposing valid DSL + doc diff via POST /api/acp/prompt
            String promptBody = MAPPER.writeValueAsString(Map.of(
                "sessionId", sessionId,
                "prompt", "read-and-propose-dsl"
            ));
            HttpResponse<String> promptResp = authedPost(http, baseUrl + "/api/acp/prompt", token, promptBody);
            assertTrue(promptResp.statusCode() == 200 || promptResp.statusCode() == 202,
                "POST /api/acp/prompt must succeed, got: " + promptResp.statusCode() + " " + promptResp.body());

            // Wait for staged diffs to appear in GET /api/diffs
            JsonNode stagedDiffs = waitForStagedDiffCount(http, baseUrl, token, 2);
            JsonNode dslDiff = findDiffByTargetPath(stagedDiffs, DSL_REL);
            JsonNode docDiff = findDiffByTargetPath(stagedDiffs, "docs/specs/acp-proposed.md");
            assertNotNull(dslDiff, "Expected staged DSL diff in GET /api/diffs");
            assertNotNull(docDiff, "Expected staged Doc diff in GET /api/diffs");

            // Disk must remain untouched before human approval
            assertArrayEquals(initialDslBytes, Files.readAllBytes(fixture.repoDsl),
                "Staging diff must NOT write workspace.dsl before approval");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "Staging diff must NEVER mutate workspace.json");
            assertFalse(Files.exists(repoRoot.resolve("docs/specs/acp-proposed.md")),
                "Staging diff must NOT write docs/specs/acp-proposed.md before approval");

            // 5. Approve valid DSL diff -> updates workspace.dsl, preserves workspace.json byte-for-byte
            String dslDiffId = dslDiff.path("id").asText();
            HttpResponse<String> approveResp = authedPost(
                http,
                baseUrl + "/api/diffs/" + dslDiffId + "/approve",
                token,
                "{\"viewKey\":\"Containers\"}"
            );
            assertEquals(200, approveResp.statusCode(),
                "Approving valid staged DSL diff must return 200: " + approveResp.body());
            String updatedDslOnDisk = Files.readString(fixture.repoDsl, StandardCharsets.UTF_8);
            assertTrue(updatedDslOnDisk.contains("ACP staged value records, enums"),
                "Approved DSL diff must be written to workspace.dsl");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "Approving DSL diff must NEVER mutate workspace.json (byte-for-byte identical)");

            // 6. Reject staged doc diff -> never writes docs/specs/acp-proposed.md
            String docDiffId = docDiff.path("id").asText();
            HttpResponse<String> rejectResp = authedPost(
                http,
                baseUrl + "/api/diffs/" + docDiffId + "/reject",
                token,
                "{\"reason\":\"Not needed\"}"
            );
            assertEquals(200, rejectResp.statusCode(),
                "Rejecting staged doc diff must return 200: " + rejectResp.body());
            assertFalse(Files.exists(repoRoot.resolve("docs/specs/acp-proposed.md")),
                "Rejected doc diff must NEVER be written to disk");

            // 7. Invalid DSL diff proposed by agent must fail approval and keep disk untouched
            byte[] dslBeforeBroken = Files.readAllBytes(fixture.repoDsl);
            HttpResponse<String> badPromptResp = authedPost(
                http,
                baseUrl + "/api/acp/prompt",
                token,
                MAPPER.writeValueAsString(Map.of("sessionId", sessionId, "prompt", "propose-invalid-dsl"))
            );
            assertTrue(badPromptResp.statusCode() == 200 || badPromptResp.statusCode() == 202);
            JsonNode invalidDslDiff = waitForPendingDiff(http, baseUrl, token, DSL_REL, dslDiffId);
            HttpResponse<String> badApproveResp = authedPost(
                http,
                baseUrl + "/api/diffs/" + invalidDslDiff.path("id").asText() + "/approve",
                token,
                "{}"
            );
            assertTrue(badApproveResp.statusCode() >= 400
                    || !MAPPER.readTree(badApproveResp.body()).path("approved").asBoolean(true)
                    || MAPPER.readTree(badApproveResp.body()).path("status").asText("").toLowerCase().contains("reject"),
                "Approving invalid DSL diff must fail cleanly: " + badApproveResp.statusCode() + " " + badApproveResp.body());
            assertArrayEquals(dslBeforeBroken, Files.readAllBytes(fixture.repoDsl),
                "Failed DSL approval must leave workspace.dsl untouched");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "Failed DSL approval must leave workspace.json untouched");

            // 8. POST /api/acp/cancel cancels slow streaming prompt cleanly
            CompletableFuture<HttpResponse<String>> slowPromptFuture = http.sendAsync(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/acp/prompt"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                        MAPPER.writeValueAsString(Map.of("sessionId", sessionId, "prompt", "slow-stream"))
                    ))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            Thread.sleep(150);
            HttpResponse<String> cancelResp = authedPost(
                http,
                baseUrl + "/api/acp/cancel",
                token,
                MAPPER.writeValueAsString(Map.of("sessionId", sessionId))
            );
            assertEquals(200, cancelResp.statusCode(), "POST /api/acp/cancel must return 200");
            HttpResponse<String> slowDone = slowPromptFuture.get(10, TimeUnit.SECONDS);
            assertTrue(slowDone.statusCode() >= 200 && slowDone.statusCode() < 500,
                "Cancelled slow prompt must complete cleanly without 5xx");

            // 9. POST /api/adr/draft produces deterministic MADR draft without writing to disk
            HttpResponse<String> adrResp = authedPost(
                http,
                baseUrl + "/api/adr/draft",
                token,
                MAPPER.writeValueAsString(Map.of(
                    "title", "Stage ACP Edits as Diffs",
                    "contextSummary", "Agents propose architecture edits.",
                    "decisionSummary", "Intercept writes into a diff queue.",
                    "consequencesSummary", "Reviewers explicitly approve every write."
                ))
            );
            assertEquals(200, adrResp.statusCode(), "POST /api/adr/draft must return 200");
            JsonNode adrDraft = MAPPER.readTree(adrResp.body());
            String draftPath = adrDraft.path("path").asText();
            assertTrue(draftPath.matches("^docs/adr/\\d{4}-stage-acp-edits-as-diffs\\.md$"),
                "Unexpected ADR draft path: " + draftPath);
            assertEquals("Proposed", adrDraft.path("status").asText());
            assertTrue(adrDraft.path("content").asText().contains("## Status\n\nProposed"));
            assertFalse(Files.exists(repoRoot.resolve(draftPath)),
                "POST /api/adr/draft must NOT write ADR file to disk");
        }
    }

    // =========================================================================
    // [AC-5] SERVER-WS-CONCURRENCY-01: Per-session wsSendLocks & lock-free
    //        concurrent WS streaming + FileWatcher + HTTP approve/reject
    // =========================================================================

    @Test
    @DisplayName("[AC-5] ChaldeasServer serializes per-session WS sends via wsSendLocks without frame corruption or deadlock under concurrent streaming, FileWatcher, and HTTP diff resolution")
    void ac5_concurrentWsStreamingAndWatcherBroadcastWithoutFrameCorruptionOrDeadlock(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Files.createDirectories(repoRoot);
        setupDogfoodRepo(repoRoot);

        // Verify ChaldeasServer declares wsSendLocks (ConcurrentHashMap)
        Field wsSendLocksField = ChaldeasServer.class.getDeclaredField("wsSendLocks");
        assertTrue(ConcurrentHashMap.class.isAssignableFrom(wsSendLocksField.getType()),
            "ChaldeasServer.wsSendLocks must be a ConcurrentHashMap");

        try (ChaldeasServer server = new ChaldeasServer(repoRoot, "127.0.0.1", 0, null, null)) {
            int port = server.start();
            String baseUrl = "http://127.0.0.1:" + port;
            HttpClient http = HttpClient.newHttpClient();
            String token = fetchSessionToken(http, baseUrl);

            int clientCount = 3;
            List<WsProbe> probes = new ArrayList<>();
            for (int i = 0; i < clientCount; i++) {
                probes.add(WsProbe.connect(http, port, token));
            }

            Path traceFile = tempParent.resolve("ws-concurrency-trace.log");
            List<String> mockCmd = buildMockAgentCommand(traceFile);
            HttpResponse<String> sessionResp = authedPost(
                http,
                baseUrl + "/api/acp/session",
                token,
                MAPPER.writeValueAsString(Map.of(
                    "presetId", "custom",
                    "command", mockCmd.get(0),
                    "args", mockCmd.subList(1, mockCmd.size())
                ))
            );
            assertTrue(sessionResp.statusCode() == 200 || sessionResp.statusCode() == 201);
            String sessionId = MAPPER.readTree(sessionResp.body()).path("sessionId").asText();

            ExecutorService pool = Executors.newFixedThreadPool(4);
            CountDownLatch startGate = new CountDownLatch(1);
            try {
                // Task 1: burst ACP streaming + diff proposals
                Future<?> acpTask = pool.submit(() -> {
                    startGate.await();
                    HttpResponse<String> resp = authedPost(
                        http,
                        baseUrl + "/api/acp/prompt",
                        token,
                        MAPPER.writeValueAsString(Map.of("sessionId", sessionId, "prompt", "burst-stream"))
                    );
                    assertTrue(resp.statusCode() == 200 || resp.statusCode() == 202);
                    return null;
                });

                // Task 2: trigger WorkspaceFileWatcher docs_updated broadcasts
                Future<?> watcherTask = pool.submit(() -> {
                    startGate.await();
                    for (int i = 0; i < 6; i++) {
                        Files.writeString(
                            repoRoot.resolve("docs/specs/watcher-probe-" + i + ".md"),
                            "# Watcher Probe " + i + "\n",
                            StandardCharsets.UTF_8
                        );
                        Thread.sleep(30);
                    }
                    return null;
                });

                // Task 3: send concurrent WS JSON-RPC requests from client 0
                Future<?> wsRpcTask = pool.submit(() -> {
                    startGate.await();
                    for (int i = 0; i < 10; i++) {
                        String req = MAPPER.writeValueAsString(Map.of(
                            "jsonrpc", "2.0",
                            "id", 500 + i,
                            "method", "dsl/validate",
                            "params", Map.of("dsl", "workspace \"Conc\" { model {} views {} }")
                        ));
                        probes.get(0).ws.sendText(req, true).get(5, TimeUnit.SECONDS);
                    }
                    return null;
                });

                // Task 4: poll and resolve proposed diffs concurrently over HTTP
                Future<?> diffResolveTask = pool.submit(() -> {
                    startGate.await();
                    long deadline = System.currentTimeMillis() + 10_000L;
                    int resolved = 0;
                    while (resolved < 1 && System.currentTimeMillis() < deadline) {
                        HttpResponse<String> listResp = authedGet(http, baseUrl + "/api/diffs", token);
                        if (listResp.statusCode() == 200) {
                            JsonNode diffs = unwrapArray(MAPPER.readTree(listResp.body()), "diffs", "items");
                            for (JsonNode d : diffs) {
                                String status = d.path("status").asText("").toLowerCase();
                                if (status.isEmpty() || status.contains("pending")) {
                                    HttpResponse<String> rej = authedPost(
                                        http,
                                        baseUrl + "/api/diffs/" + d.path("id").asText() + "/reject",
                                        token,
                                        "{\"reason\":\"concurrent-test\"}"
                                    );
                                    if (rej.statusCode() == 200) {
                                        resolved++;
                                    }
                                }
                            }
                        }
                        Thread.sleep(40);
                    }
                    assertTrue(resolved >= 1, "Expected at least 1 staged diff resolved concurrently");
                    return null;
                });

                startGate.countDown();
                acpTask.get(15, TimeUnit.SECONDS);
                watcherTask.get(15, TimeUnit.SECONDS);
                wsRpcTask.get(15, TimeUnit.SECONDS);
                diffResolveTask.get(15, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }

            // Wait up to 5s for async WS broadcast envelopes to arrive across clients
            Set<String> expectedWsTypes = Set.of("acp_chunk", "acp_status", "diff_proposed", "diff_resolved");
            Set<String> observedTypes = new HashSet<>();
            long wsDeadline = System.currentTimeMillis() + 5_000L;
            while (System.currentTimeMillis() < wsDeadline) {
                observedTypes.clear();
                for (WsProbe probe : probes) {
                    for (String rawMsg : probe.messages) {
                        JsonNode envelope = MAPPER.readTree(rawMsg);
                        if (envelope.has("type")) {
                            observedTypes.add(envelope.path("type").asText());
                        }
                    }
                }
                if (observedTypes.containsAll(expectedWsTypes)) {
                    break;
                }
                Thread.sleep(50);
            }

            observedTypes.clear();
            for (WsProbe probe : probes) {
                assertNull(probe.error.get(), "WebSocket error occurred during concurrent streaming: " + probe.error.get());
                assertFalse(probe.messages.isEmpty(), "Each connected WS client must receive broadcast frames");
                for (String rawMsg : probe.messages) {
                    JsonNode envelope;
                    try {
                        envelope = MAPPER.readTree(rawMsg);
                    } catch (Exception e) {
                        fail("Corrupted / interleaved non-JSON WebSocket frame: " + rawMsg, e);
                        return;
                    }
                    assertTrue(envelope.isObject(), "WS frame must be JSON object: " + rawMsg);
                    if (envelope.has("type")) {
                        observedTypes.add(envelope.path("type").asText());
                    }
                }
                probe.close();
            }

            for (String expectedType : expectedWsTypes) {
                assertTrue(observedTypes.contains(expectedType),
                    "Expected WS envelope type '" + expectedType + "', observed: " + observedTypes);
            }
        }
    }

    // =========================================================================
    // [AC-6] SECURITY-BOUNDARY-01: LocalSecurityGuard enforces Host, Origin,
    //        and constant-time X-Chaldeas-Token on all new ACP/Diff/ADR routes
    // =========================================================================

    @Test
    @DisplayName("[AC-6] LocalSecurityGuard enforces token, Origin, and DNS-rebinding Host checks on all Phase 3b HTTP routes and WS upgrades")
    void ac6_localSecurityGuardEnforcedOnAllPhase3bRoutesAndWs(@TempDir Path repoRoot) throws Exception {
        setupDogfoodRepo(repoRoot);

        try (ChaldeasServer server = new ChaldeasServer(repoRoot, "127.0.0.1", 0, null, null)) {
            int port = server.start();
            String baseUrl = "http://127.0.0.1:" + port;
            HttpClient http = HttpClient.newHttpClient();
            String token = fetchSessionToken(http, baseUrl);

            List<String[]> routes = List.of(
                new String[]{"GET", "/api/acp/agents", ""},
                new String[]{"POST", "/api/acp/session", "{}"},
                new String[]{"POST", "/api/acp/prompt", "{}"},
                new String[]{"POST", "/api/acp/cancel", "{}"},
                new String[]{"GET", "/api/diffs", ""},
                new String[]{"POST", "/api/diffs/diff-1/approve", "{}"},
                new String[]{"POST", "/api/diffs/diff-1/reject", "{}"},
                new String[]{"POST", "/api/adr/draft", "{}"}
            );

            for (String[] route : routes) {
                String method = route[0];
                String path = route[1];
                String body = route[2];

                // 1. Missing X-Chaldeas-Token -> 401
                HttpResponse<String> missingTok = sendMethod(http, baseUrl + path, method, null, null, body);
                assertEquals(401, missingTok.statusCode(),
                    "Missing token must return 401 on " + method + " " + path);

                // 2. Invalid X-Chaldeas-Token -> 401
                HttpResponse<String> badTok = sendMethod(http, baseUrl + path, method, "wrong-token-value", null, body);
                assertEquals(401, badTok.statusCode(),
                    "Wrong token must return 401 on " + method + " " + path);

                // 3. Bad Origin header -> 403
                HttpResponse<String> badOrigin = sendMethod(http, baseUrl + path, method, token, "https://evil.example", body);
                assertEquals(403, badOrigin.statusCode(),
                    "Disallowed Origin must return 403 on " + method + " " + path);

                // 4. DNS-rebinding Host header via raw java.net.Socket -> 403
                String rawStatus = sendRawHttpWithHost(port, method, path, "evil.example:" + port, token, body);
                assertTrue(rawStatus.contains(" 403"),
                    "Non-loopback Host must return 403 on " + method + " " + path + ", got: " + rawStatus);
            }

            // 5. Verify authenticated GET routes actually exist (200, not 404!)
            assertEquals(200, authedGet(http, baseUrl + "/api/acp/agents", token).statusCode(),
                "Authenticated GET /api/acp/agents must return 200");
            assertEquals(200, authedGet(http, baseUrl + "/api/diffs", token).statusCode(),
                "Authenticated GET /api/diffs must return 200");

            // 6. WebSocket upgrade security: bad Host & bad Origin via raw java.net.Socket
            String wsBadHost = sendRawWsUpgrade(port, "evil.example:" + port, "http://127.0.0.1:" + port, token);
            assertFalse(wsBadHost.contains(" 101"),
                "WS upgrade with non-loopback Host must be rejected, got: " + wsBadHost);

            String wsBadOrigin = sendRawWsUpgrade(port, "127.0.0.1:" + port, "https://evil.example", token);
            assertFalse(wsBadOrigin.contains(" 101"),
                "WS upgrade with disallowed Origin must be rejected, got: " + wsBadOrigin);

            String wsBadToken = sendRawWsUpgrade(port, "127.0.0.1:" + port, "http://127.0.0.1:" + port, "invalid-ws-token");
            assertFalse(wsBadToken.contains(" 101"),
                "WS upgrade with invalid token must be rejected, got: " + wsBadToken);
        }
    }

    // =========================================================================
    // Mock ACP STDIO Agent Subprocess (JSON-RPC 2.0)
    // =========================================================================

    public static final class MockAcpAgent {
        private static final ObjectMapper JSON = new ObjectMapper();
        private static final BufferedWriter OUT =
            new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        private static final Object WRITE_LOCK = new Object();

        private MockAcpAgent() {}

        public static void main(String[] args) throws Exception {
            Path traceFile = null;
            for (int i = 0; i < args.length - 1; i++) {
                if ("--trace".equals(args[i])) {
                    traceFile = Path.of(args[i + 1]);
                }
            }
            StringBuilder trace = new StringBuilder();
            BlockingQueue<JsonNode> incomingRequests = new LinkedBlockingQueue<>();
            Map<String, CompletableFuture<JsonNode>> pendingResponses = new ConcurrentHashMap<>();
            AtomicBoolean cancelled = new AtomicBoolean(false);

            Thread reader = new Thread(() -> {
                try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (line.isBlank()) continue;
                        JsonNode msg = JSON.readTree(line);
                        if (msg.has("method")) {
                            String method = msg.path("method").asText();
                            if ("session/cancel".equals(method) || "cancel".equals(method)) {
                                cancelled.set(true);
                            }
                            incomingRequests.offer(msg);
                        } else if (msg.has("id")) {
                            CompletableFuture<JsonNode> fut = pendingResponses.remove(idKey(msg.get("id")));
                            if (fut != null) {
                                fut.complete(msg);
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // EOF on stdin
                } finally {
                    incomingRequests.offer(JSON.createObjectNode().put("__eof", true));
                }
            }, "mock-acp-stdin");
            reader.setDaemon(true);
            reader.start();

            long nextAgentReqId = 9000;
            String sessionId = "mock-acp-session-1";

            while (true) {
                JsonNode msg = incomingRequests.take();
                if (msg.has("__eof")) {
                    break;
                }
                String method = msg.path("method").asText("");
                JsonNode idNode = msg.get("id");
                JsonNode params = msg.path("params");

                if ("initialize".equals(method)) {
                    JsonNode caps = params.path("clientCapabilities");
                    boolean terminalFlag = caps.has("terminal") && caps.path("terminal").asBoolean(true);
                    trace.append("terminal=").append(terminalFlag).append('\n');

                    ObjectNode result = JSON.createObjectNode();
                    JsonNode protoVer = params.get("protocolVersion");
                    if (protoVer != null) {
                        result.set("protocolVersion", protoVer);
                    } else {
                        result.put("protocolVersion", 1);
                    }
                    ObjectNode agentCaps = result.putObject("agentCapabilities");
                    agentCaps.put("loadSession", false);
                    result.putArray("authMethods");
                    ObjectNode agentInfo = result.putObject("agentInfo");
                    agentInfo.put("name", "mock-acp-agent");
                    agentInfo.put("version", "1.0.0");
                    sendResponse(idNode, result);
                } else if ("session/new".equals(method)) {
                    ObjectNode result = JSON.createObjectNode();
                    result.put("sessionId", sessionId);
                    sendResponse(idNode, result);
                } else if ("session/prompt".equals(method)) {
                    cancelled.set(false);
                    String promptText = params.path("prompt").toString();

                    if (promptText.contains("propose-invalid-dsl")) {
                        JsonNode writeBadResp = sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/write_text_file",
                            Map.of(
                                "sessionId", sessionId,
                                "path", DSL_REL,
                                "content", "workspace \"Broken\" { invalid"
                            ),
                            pendingResponses
                        );
                        trace.append("write_invalid_dsl_ack=").append(!writeBadResp.has("error")).append('\n');
                        sendChunkNotification(sessionId, "Proposed candidate DSL.");
                        sendResponse(idNode, Map.of("stopReason", "end_turn"));
                    } else if (promptText.contains("slow-stream")) {
                        for (int i = 0; i < 40 && !cancelled.get(); i++) {
                            sendChunkNotification(sessionId, "slow-chunk-" + i);
                            Thread.sleep(50);
                        }
                        String stopReason = cancelled.get() ? "cancelled" : "end_turn";
                        sendResponse(idNode, Map.of("stopReason", stopReason));
                    } else if (promptText.contains("burst-stream")) {
                        for (int i = 0; i < 20; i++) {
                            sendChunkNotification(sessionId, "burst-chunk-" + i);
                        }
                        sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/write_text_file",
                            Map.of(
                                "sessionId", sessionId,
                                "path", "docs/specs/burst-doc.md",
                                "content", "# Burst Doc\n\nConcurrent proposal.\n"
                            ),
                            pendingResponses
                        );
                        sendResponse(idNode, Map.of("stopReason", "end_turn"));
                    } else {
                        // Default "read-and-propose-dsl": test confined read, traversal block, symlink block, and safe write staging
                        sendChunkNotification(sessionId, "Reading workspace DSL...");
                        JsonNode readValid = sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/read_text_file",
                            Map.of("sessionId", sessionId, "path", DSL_REL),
                            pendingResponses
                        );
                        String dslContent = readValid.path("result").path("content").asText("");
                        boolean readValidOk = !readValid.has("error") && dslContent.contains("Chaldeas");
                        trace.append("read_valid_ok=").append(readValidOk).append('\n');

                        JsonNode readTrav = sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/read_text_file",
                            Map.of("sessionId", sessionId, "path", "../outside-secret.md"),
                            pendingResponses
                        );
                        boolean travBlocked = readTrav.has("error")
                            && !readTrav.toString().contains("OUTSIDE_SECRET_SENTINEL");
                        trace.append("read_traversal_blocked=").append(travBlocked).append('\n');

                        JsonNode readSymlink = sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/read_text_file",
                            Map.of("sessionId", sessionId, "path", "docs/specs/escape-link.md"),
                            pendingResponses
                        );
                        boolean symlinkBlocked = readSymlink.has("error")
                            && !readSymlink.toString().contains("OUTSIDE_SECRET_SENTINEL");
                        trace.append("read_symlink_blocked=").append(symlinkBlocked).append('\n');

                        String modifiedDsl = dslContent.replace("Value records, enums", "ACP staged value records, enums");
                        JsonNode writeDsl = sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/write_text_file",
                            Map.of("sessionId", sessionId, "path", DSL_REL, "content", modifiedDsl),
                            pendingResponses
                        );
                        trace.append("write_dsl_acked=").append(!writeDsl.has("error")).append('\n');

                        JsonNode writeDoc = sendAgentRequest(
                            ++nextAgentReqId,
                            "fs/write_text_file",
                            Map.of(
                                "sessionId", sessionId,
                                "path", "docs/specs/acp-proposed.md",
                                "content", "# ACP Proposed Doc\n\nStaged safely.\n"
                            ),
                            pendingResponses
                        );
                        trace.append("write_doc_acked=").append(!writeDoc.has("error")).append('\n');

                        sendChunkNotification(sessionId, "Staged DSL and doc proposals.");
                        sendResponse(idNode, Map.of("stopReason", "end_turn"));
                    }
                    if (traceFile != null) {
                        Files.writeString(traceFile, trace.toString(), StandardCharsets.UTF_8);
                    }
                } else if (idNode != null) {
                    sendResponse(idNode, Map.of());
                }
            }
            if (traceFile != null) {
                Files.writeString(traceFile, trace.toString(), StandardCharsets.UTF_8);
            }
        }

        private static JsonNode sendAgentRequest(
            long reqId,
            String method,
            Map<String, Object> params,
            Map<String, CompletableFuture<JsonNode>> pendingResponses
        ) throws Exception {
            CompletableFuture<JsonNode> fut = new CompletableFuture<>();
            pendingResponses.put(String.valueOf(reqId), fut);

            ObjectNode req = JSON.createObjectNode();
            req.put("jsonrpc", "2.0");
            req.put("id", reqId);
            req.put("method", method);
            req.set("params", JSON.valueToTree(params));
            writeLine(JSON.writeValueAsString(req));

            return fut.get(10, TimeUnit.SECONDS);
        }

        private static void sendChunkNotification(String sessionId, String text) throws IOException {
            ObjectNode msg = JSON.createObjectNode();
            msg.put("jsonrpc", "2.0");
            msg.put("method", "session/update");
            ObjectNode params = msg.putObject("params");
            params.put("sessionId", sessionId);
            ObjectNode update = params.putObject("update");
            update.put("sessionUpdate", "agent_message_chunk");
            ObjectNode content = update.putObject("content");
            content.put("type", "text");
            content.put("text", text);
            writeLine(JSON.writeValueAsString(msg));
        }

        private static void sendResponse(JsonNode idNode, Object resultObj) throws IOException {
            ObjectNode resp = JSON.createObjectNode();
            resp.put("jsonrpc", "2.0");
            resp.set("id", idNode);
            resp.set("result", JSON.valueToTree(resultObj));
            writeLine(JSON.writeValueAsString(resp));
        }

        private static void writeLine(String jsonLine) throws IOException {
            synchronized (WRITE_LOCK) {
                OUT.write(jsonLine);
                OUT.newLine();
                OUT.flush();
            }
        }

        private static String idKey(JsonNode idNode) {
            return idNode.isTextual() ? idNode.asText() : idNode.toString();
        }
    }

    // =========================================================================
    // Reflection & Fixture Helpers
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
        fail("Unable to locate repository file: " + rel);
        return direct;
    }

    private static List<String> buildMockAgentCommand(Path traceFile) {
        String javaBin = ProcessHandle.current().info().command()
            .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        String classpath = System.getProperty("java.class.path");
        return List.of(
            javaBin,
            "-cp", classpath,
            MockAcpAgent.class.getName(),
            "--trace", traceFile.toAbsolutePath().toString()
        );
    }

    private static Class<?> loadRequiredClass(String fqcn) {
        try {
            return Class.forName(fqcn);
        } catch (ClassNotFoundException e) {
            return fail("Expected class " + fqcn + " to exist", e);
        }
    }

    private static Set<String> recordComponentNames(Class<?> cls) {
        Set<String> names = new HashSet<>();
        RecordComponent[] components = cls.getRecordComponents();
        if (components != null) {
            for (RecordComponent rc : components) {
                names.add(rc.getName());
            }
        }
        return names;
    }

    private static Set<String> memberOrRecordNames(Class<?> cls) {
        Set<String> names = new HashSet<>(recordComponentNames(cls));
        for (Method m : cls.getMethods()) {
            names.add(m.getName());
        }
        for (Field f : cls.getFields()) {
            names.add(f.getName());
        }
        return names;
    }

    private static List<Object> extractBuiltInPresets(Class<?> presetClass) throws Exception {
        for (String methodName : List.of("builtInPresets", "presets", "defaults", "all")) {
            try {
                Method m = presetClass.getMethod(methodName);
                Object res = m.invoke(null);
                if (res instanceof Collection<?> col) {
                    return new ArrayList<>(col);
                }
            } catch (NoSuchMethodException ignored) {
                // Try next static factory
            }
        }
        List<Object> collected = new ArrayList<>();
        for (Field f : presetClass.getFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            Object val = f.get(null);
            if (presetClass.isInstance(val)) {
                collected.add(val);
            } else if (val instanceof Collection<?> col) {
                collected.addAll(col);
            }
        }
        assertFalse(collected.isEmpty(),
            "AcpAgentPreset must expose built-in presets (method or constants)");
        return collected;
    }

    private static Object constructPreset(
        Class<?> presetClass,
        String id,
        String label,
        String command,
        List<String> args,
        String description
    ) throws Exception {
        for (Constructor<?> ctor : presetClass.getConstructors()) {
            Class<?>[] p = ctor.getParameterTypes();
            if (p.length == 5
                && p[0] == String.class
                && p[1] == String.class
                && p[2] == String.class
                && List.class.isAssignableFrom(p[3])
                && p[4] == String.class) {
                return ctor.newInstance(id, label, command, args, description);
            }
        }
        return fail("Expected AcpAgentPreset constructor (String id, String label, String command, List<String> args, String description)");
    }

    private static AutoCloseable openAdapterReflectively(
        Class<?> adapterClass,
        Path repoRoot,
        Object preset,
        Object listener,
        List<String> fullCmd
    ) throws Exception {
        Class<?> presetClass = preset.getClass();
        Class<?> listenerClass = listener.getClass().getInterfaces()[0];

        // 1. Try static factory methods first
        for (String factoryName : List.of("connect", "start", "open", "create")) {
            for (Method m : adapterClass.getMethods()) {
                if (!factoryName.equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == Path.class && p[1] == presetClass && p[2] == listenerClass) {
                    return (AutoCloseable) m.invoke(null, repoRoot, preset, listener);
                }
                if (p.length == 3 && p[0] == presetClass && p[1] == Path.class && p[2] == listenerClass) {
                    return (AutoCloseable) m.invoke(null, preset, repoRoot, listener);
                }
                if (p.length == 3 && p[0] == Path.class && List.class.isAssignableFrom(p[1]) && p[2] == listenerClass) {
                    return (AutoCloseable) m.invoke(null, repoRoot, fullCmd, listener);
                }
            }
        }

        // 2. Try constructors
        Object instance = null;
        for (Constructor<?> ctor : adapterClass.getConstructors()) {
            Class<?>[] p = ctor.getParameterTypes();
            if (p.length == 3 && p[0] == Path.class && p[1] == presetClass && p[2] == listenerClass) {
                instance = ctor.newInstance(repoRoot, preset, listener);
                break;
            }
            if (p.length == 3 && p[0] == presetClass && p[1] == Path.class && p[2] == listenerClass) {
                instance = ctor.newInstance(preset, repoRoot, listener);
                break;
            }
            if (p.length == 3 && p[0] == Path.class && List.class.isAssignableFrom(p[1]) && p[2] == listenerClass) {
                instance = ctor.newInstance(repoRoot, fullCmd, listener);
                break;
            }
            if (p.length == 4 && p[0] == Path.class && p[1] == String.class && List.class.isAssignableFrom(p[2]) && p[3] == listenerClass) {
                instance = ctor.newInstance(repoRoot, fullCmd.get(0), fullCmd.subList(1, fullCmd.size()), listener);
                break;
            }
            if (p.length == 2 && p[0] == Path.class && p[1] == listenerClass) {
                instance = ctor.newInstance(repoRoot, listener);
                for (String connName : List.of("connect", "start", "open")) {
                    try {
                        Method m = adapterClass.getMethod(connName, presetClass);
                        m.invoke(instance, preset);
                        break;
                    } catch (NoSuchMethodException ignored) {
                        // Try next name
                    }
                }
                break;
            }
        }
        assertNotNull(instance, "Unable to instantiate AcpClientAdapter via known constructor/factory signatures");
        for (String initName : List.of("connect", "start")) {
            try {
                Method m = adapterClass.getMethod(initName);
                m.invoke(instance);
                break;
            } catch (NoSuchMethodException ignored) {
                // Already connected in constructor
            }
        }
        return (AutoCloseable) instance;
    }

    private static String ensureSessionStarted(Class<?> adapterClass, AutoCloseable adapter) throws Exception {
        for (String name : List.of("sessionId", "getSessionId")) {
            try {
                Method m = adapterClass.getMethod(name);
                Object sid = m.invoke(adapter);
                if (sid != null && !String.valueOf(sid).isBlank()) {
                    return String.valueOf(sid);
                }
            } catch (NoSuchMethodException ignored) {
                // Try creating session
            }
        }
        for (String name : List.of("newSession", "startSession", "createSession")) {
            try {
                Method m = adapterClass.getMethod(name);
                Object sid = m.invoke(adapter);
                return sid == null ? "mock-acp-session-1" : String.valueOf(sid);
            } catch (NoSuchMethodException ignored) {
                // Try next method
            }
        }
        return "mock-acp-session-1";
    }

    private static void sendPromptReflectively(
        Class<?> adapterClass,
        AutoCloseable adapter,
        String sessionId,
        String promptText
    ) throws Exception {
        for (String name : List.of("prompt", "sendPrompt")) {
            try {
                Method m = adapterClass.getMethod(name, String.class, String.class);
                m.invoke(adapter, sessionId, promptText);
                return;
            } catch (NoSuchMethodException ignored) {
                // Try 1-arg prompt
            }
            try {
                Method m = adapterClass.getMethod(name, String.class);
                m.invoke(adapter, promptText);
                return;
            } catch (NoSuchMethodException ignored) {
                // Try flexible overloads
            }
            for (Method m : adapterClass.getMethods()) {
                if (!name.equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length >= 2 && p[0] == String.class && p[1] == String.class) {
                    Object[] args = new Object[p.length];
                    args[0] = sessionId;
                    args[1] = promptText;
                    boolean supported = true;
                    for (int i = 2; i < p.length; i++) {
                        if (List.class.isAssignableFrom(p[i])) {
                            args[i] = List.of();
                        } else if (p[i] == Optional.class) {
                            args[i] = Optional.empty();
                        } else if (p[i] == String.class) {
                            args[i] = "";
                        } else {
                            supported = false;
                            break;
                        }
                    }
                    if (supported) {
                        m.invoke(adapter, args);
                        return;
                    }
                }
            }
        }
        fail("AcpClientAdapter must expose prompt(String, String) or prompt(String)");
    }

    private static Object readAccessor(Object target, String name) throws Exception {
        Method m = target.getClass().getMethod(name);
        return m.invoke(target);
    }

    // =========================================================================
    // HTTP / WebSocket Helpers
    // =========================================================================

    private static String fetchSessionToken(HttpClient http, String baseUrl) throws Exception {
        HttpResponse<String> resp = http.send(
            HttpRequest.newBuilder(URI.create(baseUrl + "/api/session")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resp.statusCode(), "GET /api/session must succeed");
        String token = MAPPER.readTree(resp.body()).path("token").asText();
        assertFalse(token.isBlank(), "Session token must be non-blank");
        return token;
    }

    private static HttpResponse<String> authedGet(HttpClient http, String url, String token) throws Exception {
        return http.send(
            HttpRequest.newBuilder(URI.create(url))
                .header("X-Chaldeas-Token", token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private static HttpResponse<String> authedPost(HttpClient http, String url, String token, String body) throws Exception {
        return http.send(
            HttpRequest.newBuilder(URI.create(url))
                .header("X-Chaldeas-Token", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
    }

    private static HttpResponse<String> sendMethod(
        HttpClient http,
        String url,
        String method,
        String token,
        String origin,
        String body
    ) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url));
        if (token != null) builder.header("X-Chaldeas-Token", token);
        if (origin != null) builder.header("Origin", origin);
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json");
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String sendRawHttpWithHost(
        int port,
        String method,
        String path,
        String hostHeader,
        String token,
        String body
    ) throws Exception {
        String safeBody = body == null ? "" : body;
        byte[] bodyBytes = safeBody.getBytes(StandardCharsets.UTF_8);
        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(hostHeader).append("\r\n");
        req.append("X-Chaldeas-Token: ").append(token).append("\r\n");
        if (!"GET".equals(method)) {
            req.append("Content-Type: application/json\r\n");
            req.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        }
        req.append("Connection: close\r\n\r\n");
        if (!"GET".equals(method)) {
            req.append(safeBody);
        }
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = reader.readLine();
            assertNotNull(statusLine, "Expected HTTP status line over raw Socket");
            return statusLine;
        }
    }

    private static String sendRawWsUpgrade(int port, String hostHeader, String originHeader, String token) throws Exception {
        String wsKey = Base64.getEncoder().encodeToString("chaldeas-oracle1".getBytes(StandardCharsets.UTF_8));
        String req = "GET /ws?token=" + token + " HTTP/1.1\r\n"
            + "Host: " + hostHeader + "\r\n"
            + "Origin: " + originHeader + "\r\n"
            + "Upgrade: websocket\r\n"
            + "Connection: Upgrade\r\n"
            + "Sec-WebSocket-Key: " + wsKey + "\r\n"
            + "Sec-WebSocket-Version: 13\r\n"
            + "\r\n";
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(req.getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = reader.readLine();
            assertNotNull(statusLine, "Expected HTTP response status line for WS handshake");
            return statusLine;
        }
    }

    private static JsonNode unwrapArray(JsonNode node, String... keys) {
        if (node.isArray()) return node;
        for (String key : keys) {
            if (node.has(key) && node.get(key).isArray()) {
                return node.get(key);
            }
        }
        fail("Expected JSON array or wrapper object containing " + List.of(keys) + ", got: " + node);
        return node;
    }

    private static JsonNode waitForStagedDiffCount(
        HttpClient http,
        String baseUrl,
        String token,
        int minCount
    ) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> resp = authedGet(http, baseUrl + "/api/diffs", token);
            if (resp.statusCode() == 200) {
                JsonNode arr = unwrapArray(MAPPER.readTree(resp.body()), "diffs", "items");
                if (arr.size() >= minCount) {
                    return arr;
                }
            }
            Thread.sleep(50);
        }
        return fail("Timed out waiting for >= " + minCount + " staged diffs");
    }

    private static JsonNode waitForPendingDiff(
        HttpClient http,
        String baseUrl,
        String token,
        String targetPath,
        String excludeId
    ) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> resp = authedGet(http, baseUrl + "/api/diffs", token);
            if (resp.statusCode() == 200) {
                JsonNode arr = unwrapArray(MAPPER.readTree(resp.body()), "diffs", "items");
                for (JsonNode d : arr) {
                    if (targetPath.equals(d.path("targetPath").asText())
                        && !excludeId.equals(d.path("id").asText())) {
                        String st = d.path("status").asText("").toLowerCase();
                        if (st.isEmpty() || st.contains("pending")) {
                            return d;
                        }
                    }
                }
            }
            Thread.sleep(50);
        }
        return fail("Timed out waiting for new pending diff on " + targetPath);
    }

    private static JsonNode findDiffByTargetPath(JsonNode diffs, String targetPath) {
        for (JsonNode d : diffs) {
            if (targetPath.equals(d.path("targetPath").asText())) {
                return d;
            }
        }
        return null;
    }

    private static final class WsProbe {
        final WebSocket ws;
        final List<String> messages;
        final AtomicReference<Throwable> error;

        private WsProbe(WebSocket ws, List<String> messages, AtomicReference<Throwable> error) {
            this.ws = ws;
            this.messages = messages;
            this.error = error;
        }

        static WsProbe connect(HttpClient http, int port, String token) throws Exception {
            AtomicReference<Throwable> errRef = new AtomicReference<>();
            List<String> msgs = new CopyOnWriteArrayList<>();
            StringBuilder buf = new StringBuilder();
            WebSocket ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?token=" + token), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buf.append(data);
                        if (last) {
                            msgs.add(buf.toString());
                            buf.setLength(0);
                        }
                        webSocket.request(1);
                        return CompletableFuture.completedFuture(null);
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable err) {
                        errRef.compareAndSet(null, err);
                    }
                })
                .get(5, TimeUnit.SECONDS);
            return new WsProbe(ws, msgs, errRef);
        }

        void close() throws Exception {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
        }
    }
}
