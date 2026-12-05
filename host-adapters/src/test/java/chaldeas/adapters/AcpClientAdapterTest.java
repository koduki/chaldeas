package chaldeas.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class AcpClientAdapterTest {

    @Test
    void builtInPresetsContainExpectedAgents() {
        List<AcpAgentPreset> presets = AcpAgentPreset.builtInPresets();
        Set<String> ids = presets.stream().map(AcpAgentPreset::id).collect(Collectors.toSet());
        assertTrue(ids.containsAll(List.of("codex", "claude-code", "gemini", "custom")));
        assertTrue(AcpAgentPreset.findById("codex").isPresent());
        assertTrue(AcpAgentPreset.findById("unknown").isEmpty());
        assertEquals(List.of("codex", "--acp"), AcpAgentPreset.CODEX.fullCommand());
        assertEquals(List.of(), AcpAgentPreset.CUSTOM.fullCommand());
    }

    @Test
    void stagedDiffProposalWithStatusCreatesUpdatedCopy() {
        StagedDiffProposal pending = new StagedDiffProposal(
            "diff-1",
            "docs/architecture/workspace.dsl",
            "dsl",
            "old\n",
            "new\n",
            "--- a/docs/architecture/workspace.dsl\n+++ b/docs/architecture/workspace.dsl\n@@ -1,1 +1,1 @@\n-old\n+new\n",
            1,
            1,
            "pending"
        );
        StagedDiffProposal approved = pending.withStatus("approved");
        assertEquals("pending", pending.status());
        assertEquals("approved", approved.status());
        assertEquals(pending.id(), approved.id());
    }

    @Test
    void acpClientAdapterConfinesReadsStagesWritesAndStreamsChunks(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Path dslFile = repoRoot.resolve("docs/architecture/workspace.dsl");
        Files.createDirectories(dslFile.getParent());
        String originalDsl = "workspace \"Test\" {\n    model {}\n}\n";
        Files.writeString(dslFile, originalDsl, StandardCharsets.UTF_8);

        Path outsideSecret = tempParent.resolve("outside-secret.txt");
        Files.writeString(outsideSecret, "DO_NOT_LEAK_SECRET", StandardCharsets.UTF_8);
        Path symlinkEscape = repoRoot.resolve("docs/escape-link.md");
        Files.createSymbolicLink(symlinkEscape, outsideSecret);

        Path traceFile = tempParent.resolve("adapter-unit-trace.log");
        List<String> cmd = buildMockAgentCommand(traceFile);
        AcpAgentPreset preset = new AcpAgentPreset(
            "custom",
            "Unit Mock Agent",
            cmd.get(0),
            cmd.subList(1, cmd.size()),
            "Unit test mock ACP agent"
        );

        List<String> chunks = new CopyOnWriteArrayList<>();
        List<String> statuses = new CopyOnWriteArrayList<>();
        List<StagedDiffProposal> proposals = new CopyOnWriteArrayList<>();
        List<String> errors = new CopyOnWriteArrayList<>();

        AcpEventListener listener = new AcpEventListener() {
            @Override
            public void onChunk(String sessionId, String kind, String text) {
                chunks.add(kind + ":" + text);
            }

            @Override
            public void onStatus(String sessionId, String status, String detail) {
                statuses.add(status);
            }

            @Override
            public void onDiffProposed(StagedDiffProposal proposal) {
                proposals.add(proposal);
            }

            @Override
            public void onError(String sessionId, String message) {
                errors.add(message);
            }
        };

        try (AcpClientAdapter adapter = AcpClientAdapter.connect(repoRoot, preset, listener)) {
            assertTrue(adapter.isConnected());
            assertNotNull(adapter.sessionId());
            String stopReason = adapter.prompt(adapter.sessionId(), "exercise-all");
            assertEquals("end_turn", stopReason);
        }

        String trace = Files.readString(traceFile, StandardCharsets.UTF_8);
        assertTrue(trace.contains("terminal=false"), "Must advertise terminal=false:\n" + trace);
        assertTrue(trace.contains("read_ok=true"), "Confined read must succeed:\n" + trace);
        assertTrue(trace.contains("traversal_blocked=true"), "Traversal read must be rejected:\n" + trace);
        assertTrue(trace.contains("symlink_blocked=true"), "Symlink escape read must be rejected:\n" + trace);
        assertTrue(trace.contains("write_escape_blocked=true"), "Traversal write must be rejected:\n" + trace);
        assertTrue(trace.contains("write_dsl_ok=true"), "Staged DSL write must be acknowledged:\n" + trace);
        assertTrue(trace.contains("write_doc_ok=true"), "Staged doc write must be acknowledged:\n" + trace);
        assertFalse(trace.contains("DO_NOT_LEAK_SECRET"), "Outside secret must never leak");

        assertEquals(2, proposals.size());
        StagedDiffProposal dslProposal = proposals.get(0);
        assertEquals("docs/architecture/workspace.dsl", dslProposal.targetPath());
        assertEquals("dsl", dslProposal.targetKind());
        assertEquals("pending", dslProposal.status());
        assertTrue(dslProposal.addedLines() >= 1);
        assertTrue(dslProposal.unifiedDiff().contains("@@"));

        StagedDiffProposal docProposal = proposals.get(1);
        assertEquals("docs/specs/new-note.md", docProposal.targetPath());
        assertEquals("doc", docProposal.targetKind());
        assertEquals("", docProposal.originalContent());
        assertTrue(docProposal.addedLines() >= 1);

        assertFalse(chunks.isEmpty(), "Expected streaming chunks");
        assertTrue(statuses.contains("connected"));
        assertTrue(statuses.contains("disconnected"));
        assertTrue(errors.isEmpty(), "Unexpected errors: " + errors);

        // Disk must remain untouched
        assertEquals(originalDsl, Files.readString(dslFile, StandardCharsets.UTF_8));
        assertFalse(Files.exists(repoRoot.resolve("docs/specs/new-note.md")));
    }

    private static List<String> buildMockAgentCommand(Path traceFile) {
        String javaBin = ProcessHandle.current().info().command()
            .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        String classpath = System.getProperty("java.class.path");
        return List.of(
            javaBin,
            "-cp", classpath,
            UnitMockAcpAgent.class.getName(),
            "--trace", traceFile.toAbsolutePath().toString()
        );
    }

    public static final class UnitMockAcpAgent {
        private static final ObjectMapper JSON = new ObjectMapper();
        private static final BufferedWriter OUT =
            new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        private static final Object WRITE_LOCK = new Object();

        private UnitMockAcpAgent() {}

        public static void main(String[] args) throws Exception {
            Path traceFile = null;
            for (int i = 0; i < args.length - 1; i++) {
                if ("--trace".equals(args[i])) {
                    traceFile = Path.of(args[i + 1]);
                }
            }
            StringBuilder trace = new StringBuilder();
            BlockingQueue<JsonNode> incoming = new LinkedBlockingQueue<>();
            Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
            AtomicBoolean eof = new AtomicBoolean(false);

            Thread reader = new Thread(() -> {
                try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (line.isBlank()) continue;
                        JsonNode msg = JSON.readTree(line);
                        if (msg.has("method")) {
                            incoming.offer(msg);
                        } else if (msg.has("id")) {
                            JsonNode id = msg.get("id");
                            String key = id.isTextual() ? id.asText() : id.toString();
                            CompletableFuture<JsonNode> fut = pending.remove(key);
                            if (fut != null) {
                                fut.complete(msg);
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // EOF
                } finally {
                    eof.set(true);
                    incoming.offer(JSON.createObjectNode().put("__eof", true));
                }
            }, "unit-mock-acp-stdin");
            reader.setDaemon(true);
            reader.start();

            long nextId = 100;
            String sessionId = "unit-session-1";
            while (true) {
                JsonNode msg = incoming.take();
                if (msg.has("__eof")) break;
                String method = msg.path("method").asText("");
                JsonNode idNode = msg.get("id");
                JsonNode params = msg.path("params");

                if ("initialize".equals(method)) {
                    boolean terminal = params.path("clientCapabilities").path("terminal").asBoolean(true);
                    trace.append("terminal=").append(terminal).append('\n');
                    ObjectNode result = JSON.createObjectNode();
                    result.put("protocolVersion", params.path("protocolVersion").asInt(1));
                    result.putObject("agentCapabilities").put("loadSession", false);
                    result.putArray("authMethods");
                    result.putObject("agentInfo").put("name", "unit-mock-agent").put("version", "1.0.0");
                    sendResponse(idNode, result);
                } else if ("session/new".equals(method)) {
                    sendResponse(idNode, Map.of("sessionId", sessionId));
                } else if ("session/prompt".equals(method)) {
                    sendChunk(sessionId, "Starting review...");

                    JsonNode readOk = sendRequest(++nextId, "fs/read_text_file",
                        Map.of("sessionId", sessionId, "path", "docs/architecture/workspace.dsl"), pending);
                    trace.append("read_ok=").append(!readOk.has("error")
                        && readOk.path("result").path("content").asText().contains("workspace \"Test\"")).append('\n');

                    JsonNode readTrav = sendRequest(++nextId, "fs/read_text_file",
                        Map.of("sessionId", sessionId, "path", "../outside-secret.txt"), pending);
                    trace.append("traversal_blocked=").append(readTrav.has("error")
                        && !readTrav.toString().contains("DO_NOT_LEAK_SECRET")).append('\n');

                    JsonNode readSym = sendRequest(++nextId, "fs/read_text_file",
                        Map.of("sessionId", sessionId, "path", "docs/escape-link.md"), pending);
                    trace.append("symlink_blocked=").append(readSym.has("error")
                        && !readSym.toString().contains("DO_NOT_LEAK_SECRET")).append('\n');

                    JsonNode writeEscape = sendRequest(++nextId, "fs/write_text_file",
                        Map.of("sessionId", sessionId, "path", "../escape.txt", "content", "nope"), pending);
                    trace.append("write_escape_blocked=").append(writeEscape.has("error")).append('\n');

                    JsonNode writeDsl = sendRequest(++nextId, "fs/write_text_file",
                        Map.of("sessionId", sessionId, "path", "docs/architecture/workspace.dsl",
                            "content", "workspace \"Test\" {\n    model {\n        u = person \"User\"\n    }\n}\n"), pending);
                    trace.append("write_dsl_ok=").append(!writeDsl.has("error")).append('\n');

                    JsonNode writeDoc = sendRequest(++nextId, "fs/write_text_file",
                        Map.of("sessionId", sessionId, "path", "docs/specs/new-note.md",
                            "content", "# New Note\n"), pending);
                    trace.append("write_doc_ok=").append(!writeDoc.has("error")).append('\n');

                    sendChunk(sessionId, "Done.");
                    sendResponse(idNode, Map.of("stopReason", "end_turn"));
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

        private static JsonNode sendRequest(
            long id,
            String method,
            Map<String, Object> params,
            Map<String, CompletableFuture<JsonNode>> pending
        ) throws Exception {
            CompletableFuture<JsonNode> fut = new CompletableFuture<>();
            pending.put(String.valueOf(id), fut);
            ObjectNode req = JSON.createObjectNode();
            req.put("jsonrpc", "2.0");
            req.put("id", id);
            req.put("method", method);
            req.set("params", JSON.valueToTree(params));
            writeLine(JSON.writeValueAsString(req));
            return fut.get(10, TimeUnit.SECONDS);
        }

        private static void sendChunk(String sessionId, String text) throws IOException {
            ObjectNode msg = JSON.createObjectNode();
            msg.put("jsonrpc", "2.0");
            msg.put("method", "session/update");
            ObjectNode params = msg.putObject("params");
            params.put("sessionId", sessionId);
            ObjectNode update = params.putObject("update");
            update.put("sessionUpdate", "agent_message_chunk");
            update.putObject("content").put("type", "text").put("text", text);
            writeLine(JSON.writeValueAsString(msg));
        }

        private static void sendResponse(JsonNode idNode, Object result) throws IOException {
            ObjectNode resp = JSON.createObjectNode();
            resp.put("jsonrpc", "2.0");
            resp.set("id", idNode);
            resp.set("result", JSON.valueToTree(result));
            writeLine(JSON.writeValueAsString(resp));
        }

        private static void writeLine(String line) throws IOException {
            synchronized (WRITE_LOCK) {
                OUT.write(line);
                OUT.newLine();
                OUT.flush();
            }
        }
    }
}
