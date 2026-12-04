package chaldeas.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpServerAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void stdioHandshakeListsExactEightToolsAndHandlesSuccessAndErrors() throws Exception {
        AtomicReference<Optional<String>> capturedInspectDsl = new AtomicReference<>();
        AtomicReference<SelectionCall> capturedSelection = new AtomicReference<>();
        AtomicReference<SaveDslCall> capturedSaveDsl = new AtomicReference<>();

        McpToolExecutor executor = new McpToolExecutor() {
            @Override
            public ToolCallOutcome validateDsl(String dsl) {
                return new ToolCallOutcome(
                    true,
                    "{\"valid\":true,\"workspaceName\":\"Chaldeas\",\"viewCount\":2,\"violationCount\":0}"
                );
            }

            @Override
            public ToolCallOutcome inspectWorkspace(Optional<String> candidateDsl) {
                capturedInspectDsl.set(candidateDsl);
                return new ToolCallOutcome(
                    true,
                    "{\"valid\":true,\"workspaceName\":\"Chaldeas\",\"summary\":{\"total\":0,\"error\":0,\"warning\":0,\"info\":0}}"
                );
            }

            @Override
            public ToolCallOutcome getWorkspaceSummary() {
                return new ToolCallOutcome(true, "{\"workspaceName\":\"Chaldeas\",\"views\":[]}");
            }

            @Override
            public ToolCallOutcome getSelectionContext(
                String viewKey,
                List<String> nodeIds,
                List<String> edgeIds,
                boolean includeAdrContent
            ) {
                capturedSelection.set(new SelectionCall(viewKey, nodeIds, edgeIds, includeAdrContent));
                return new ToolCallOutcome(
                    true,
                    "{\"viewKey\":\"" + viewKey + "\",\"promptSummary\":\"# Context\"}"
                );
            }

            @Override
            public ToolCallOutcome listDocs() {
                return new ToolCallOutcome(true, "{\"docs\":[{\"path\":\"docs/requirements.md\"}]}");
            }

            @Override
            public ToolCallOutcome readDoc(String path) {
                if (path.contains("..")) {
                    return new ToolCallOutcome(false, "Path escapes repository root");
                }
                return new ToolCallOutcome(true, "{\"path\":\"" + path + "\",\"content\":\"# Doc\"}");
            }

            @Override
            public ToolCallOutcome saveDsl(String dsl, Optional<String> viewKey) {
                capturedSaveDsl.set(new SaveDslCall(dsl, viewKey));
                return new ToolCallOutcome(true, "{\"saved\":true}");
            }

            @Override
            public ToolCallOutcome saveDoc(String path, String content) {
                if ("docs/throw.md".equals(path)) {
                    throw new IllegalStateException("Disk write rejected");
                }
                return new ToolCallOutcome(true, "{\"path\":\"" + path + "\",\"saved\":true}");
            }
        };

        PipedOutputStream clientToServerOut = new PipedOutputStream();
        PipedInputStream serverIn = new PipedInputStream(clientToServerOut, 65536);
        PipedOutputStream serverOut = new PipedOutputStream();
        PipedInputStream clientFromServerIn = new PipedInputStream(serverOut, 65536);

        ExecutorService readerPool = Executors.newSingleThreadExecutor();
        try (
            McpServerAdapter adapter = McpServerAdapter.startStdio(executor, serverIn, serverOut);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(clientToServerOut, StandardCharsets.UTF_8));
            BufferedReader reader = new BufferedReader(new InputStreamReader(clientFromServerIn, StandardCharsets.UTF_8))
        ) {
            // 1. initialize
            sendJson(writer, Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "method", "initialize",
                "params", Map.of(
                    "protocolVersion", "2025-03-26",
                    "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "chaldeas-test", "version", "1.0.0")
                )
            ));
            JsonNode initResp = readJson(reader, readerPool);
            assertEquals(1, initResp.get("id").asInt());
            assertEquals("chaldeas", initResp.path("result").path("serverInfo").path("name").asText());
            assertEquals("0.1.0", initResp.path("result").path("serverInfo").path("version").asText());
            assertTrue(initResp.path("result").path("capabilities").has("tools"));

            // 2. notifications/initialized
            sendJson(writer, Map.of(
                "jsonrpc", "2.0",
                "method", "notifications/initialized",
                "params", Map.of()
            ));

            // 3. tools/list
            sendJson(writer, Map.of(
                "jsonrpc", "2.0",
                "id", 2,
                "method", "tools/list",
                "params", Map.of()
            ));
            JsonNode listResp = readJson(reader, readerPool);
            JsonNode tools = listResp.path("result").path("tools");
            assertTrue(tools.isArray());
            assertEquals(8, tools.size());

            Map<String, JsonNode> toolsByName = new LinkedHashMap<>();
            for (JsonNode tool : tools) {
                toolsByName.put(tool.get("name").asText(), tool);
                JsonNode schema = tool.path("inputSchema");
                assertEquals("object", schema.path("type").asText(), "Tool schema type must be object");
                assertFalse(
                    schema.path("additionalProperties").asBoolean(true),
                    "Tool " + tool.get("name").asText() + " must set additionalProperties=false"
                );
            }
            assertEquals(
                Set.of(
                    "validate_dsl",
                    "inspect_workspace",
                    "get_workspace_summary",
                    "get_selection_context",
                    "list_docs",
                    "read_doc",
                    "save_dsl",
                    "save_doc"
                ),
                toolsByName.keySet()
            );

            // 4. tools/call success (validate_dsl)
            sendJson(writer, toolCall(3, "validate_dsl", Map.of("dsl", "workspace \"Chaldeas\" {}")));
            JsonNode validateResp = readJson(reader, readerPool);
            JsonNode validateResult = validateResp.path("result");
            assertFalse(validateResult.path("isError").asBoolean(true));
            assertEquals("text", validateResult.path("content").get(0).path("type").asText());
            JsonNode validateTextPayload = MAPPER.readTree(validateResult.path("content").get(0).path("text").asText());
            assertTrue(validateTextPayload.path("valid").asBoolean());
            assertEquals("Chaldeas", validateResult.path("structuredContent").path("workspaceName").asText());

            // 5. tools/call with optional args & arrays (get_selection_context)
            sendJson(writer, toolCall(4, "get_selection_context", Map.of(
                "viewKey", "Containers",
                "nodeIds", List.of("n1", "n2"),
                "edgeIds", List.of("e1"),
                "includeAdrContent", true
            )));
            JsonNode selResp = readJson(reader, readerPool);
            assertFalse(selResp.path("result").path("isError").asBoolean(true));
            assertEquals("Containers", selResp.path("result").path("structuredContent").path("viewKey").asText());
            assertNotNull(capturedSelection.get());
            assertEquals("Containers", capturedSelection.get().viewKey());
            assertEquals(List.of("n1", "n2"), capturedSelection.get().nodeIds());
            assertEquals(List.of("e1"), capturedSelection.get().edgeIds());
            assertTrue(capturedSelection.get().includeAdrContent());

            // 6. tools/call optional arg omitted and provided (inspect_workspace)
            sendJson(writer, toolCall(5, "inspect_workspace", Map.of()));
            JsonNode inspectEmptyResp = readJson(reader, readerPool);
            assertFalse(inspectEmptyResp.path("result").path("isError").asBoolean(true));
            assertEquals(Optional.empty(), capturedInspectDsl.get());

            sendJson(writer, toolCall(6, "inspect_workspace", Map.of("dsl", "workspace {}")));
            JsonNode inspectDslResp = readJson(reader, readerPool);
            assertFalse(inspectDslResp.path("result").path("isError").asBoolean(true));
            assertEquals(Optional.of("workspace {}"), capturedInspectDsl.get());

            // 7. Remaining read/write success tools
            sendJson(writer, toolCall(7, "get_workspace_summary", Map.of()));
            assertFalse(readJson(reader, readerPool).path("result").path("isError").asBoolean(true));

            sendJson(writer, toolCall(8, "list_docs", Map.of()));
            assertFalse(readJson(reader, readerPool).path("result").path("isError").asBoolean(true));

            sendJson(writer, toolCall(9, "save_dsl", Map.of("dsl", "workspace {}", "viewKey", "SystemContext")));
            assertFalse(readJson(reader, readerPool).path("result").path("isError").asBoolean(true));
            assertEquals(new SaveDslCall("workspace {}", Optional.of("SystemContext")), capturedSaveDsl.get());

            sendJson(writer, toolCall(10, "save_doc", Map.of("path", "docs/adr/0001.md", "content", "# ADR")));
            assertFalse(readJson(reader, readerPool).path("result").path("isError").asBoolean(true));

            // 8. tools/call outcome.ok == false -> isError: true with {"error":"..."}
            sendJson(writer, toolCall(11, "read_doc", Map.of("path", "../secrets.txt")));
            JsonNode errOutcomeResp = readJson(reader, readerPool);
            assertTrue(errOutcomeResp.path("result").path("isError").asBoolean(false));
            JsonNode errOutcomeJson = MAPPER.readTree(
                errOutcomeResp.path("result").path("content").get(0).path("text").asText()
            );
            assertEquals("Path escapes repository root", errOutcomeJson.path("error").asText());

            // 9. tools/call throwing exception -> isError: true without crashing server
            sendJson(writer, toolCall(12, "save_doc", Map.of("path", "docs/throw.md", "content", "# Boom")));
            JsonNode exResp = readJson(reader, readerPool);
            assertTrue(exResp.path("result").path("isError").asBoolean(false));
            JsonNode exJson = MAPPER.readTree(exResp.path("result").path("content").get(0).path("text").asText());
            assertEquals("Disk write rejected", exJson.path("error").asText());

            // 10. Strict schema validation rejects extra properties with isError: true
            sendJson(writer, toolCall(13, "validate_dsl", Map.of("dsl", "workspace {}", "extraField", true)));
            JsonNode invalidArgResp = readJson(reader, readerPool);
            assertTrue(invalidArgResp.path("result").path("isError").asBoolean(false));

            // Idempotent close check
            adapter.close();
        } finally {
            readerPool.shutdownNow();
        }
    }

    private static Map<String, Object> toolCall(int id, String name, Map<String, Object> arguments) {
        return Map.of(
            "jsonrpc", "2.0",
            "id", id,
            "method", "tools/call",
            "params", Map.of(
                "name", name,
                "arguments", arguments
            )
        );
    }

    private static void sendJson(BufferedWriter writer, Map<String, Object> payload) throws Exception {
        writer.write(MAPPER.writeValueAsString(payload));
        writer.newLine();
        writer.flush();
    }

    private static JsonNode readJson(BufferedReader reader, ExecutorService executor) throws Exception {
        Future<String> lineFuture = executor.submit(reader::readLine);
        String line = lineFuture.get(10, TimeUnit.SECONDS);
        assertNotNull(line, "Expected JSON-RPC response line from MCP server");
        return MAPPER.readTree(line);
    }

    private record SelectionCall(String viewKey, List<String> nodeIds, List<String> edgeIds, boolean includeAdrContent) {}

    private record SaveDslCall(String dsl, Optional<String> viewKey) {}
}
