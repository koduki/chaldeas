package chaldeas.server;

import chaldeas.adapters.StagedDiffProposal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Focused integration tests for {@link AcpSessionManager}, {@link NgjCoreInvoker} Phase 3b wrappers,
 * and {@link ChaldeasServer} ACP / Diff / ADR endpoints.
 */
class AcpServerIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MINIMAL_DSL = """
        workspace "Integration" "Integration test workspace" {
            model {
                user = person "Architect"
                sys = softwareSystem "Chaldeas" {
                    api = container "API" "REST API" "Java"
                }
                user -> api "Uses"
            }
            views {
                systemContext sys "SystemContext" {
                    include *
                    autoLayout
                }
                container sys "Containers" {
                    include *
                    autoLayout
                }
            }
        }
        """;

    private Path setupRepo(Path repoRoot) throws Exception {
        Path dsl = repoRoot.resolve("docs/architecture/workspace.dsl");
        Path json = repoRoot.resolve("docs/architecture/workspace.json");
        Path adr1 = repoRoot.resolve("docs/adr/0001-initial-architecture.md");
        Files.createDirectories(dsl.getParent());
        Files.createDirectories(adr1.getParent());
        Files.writeString(dsl, MINIMAL_DSL, StandardCharsets.UTF_8);
        Files.writeString(json, "{\"manual\":\"keep\"}\n", StandardCharsets.UTF_8);
        Files.writeString(adr1, "# 0001. Initial Architecture\n\n## Status\n\nAccepted\n", StandardCharsets.UTF_8);
        return dsl;
    }

    @Test
    @DisplayName("AcpSessionManager stages, approves, and rejects diffs via YAME DiffReviewFlow while emitting WS events")
    void acpSessionManagerStagesAndResolvesDiffs(@TempDir Path repoRoot) throws Exception {
        Path dslPath = setupRepo(repoRoot);
        Path jsonPath = repoRoot.resolve("docs/architecture/workspace.json");
        byte[] jsonBefore = Files.readAllBytes(jsonPath);

        NgjCoreInvoker invoker = new NgjCoreInvoker(
            repoRoot,
            "docs/architecture/workspace.dsl",
            "docs/architecture/workspace.json"
        );
        List<String> wsEvents = new ArrayList<>();
        try (AcpSessionManager manager = new AcpSessionManager(repoRoot, invoker, wsEvents::add)) {
            assertTrue(manager.listAgents().size() >= 4);

            // Stage ADR draft into diff queue without touching disk
            NgjCoreInvoker.CoreResult draftRes = manager.createAdrDraft(
                "Adopt Staged Diff Queue",
                "Agents propose architecture changes.",
                "Stage all writes for review.",
                "Every change is explicitly approved.",
                true
            );
            assertTrue(draftRes.ok(), "ADR draft creation must succeed: " + draftRes.value());
            JsonNode draftJson = MAPPER.readTree(draftRes.value());
            String expectedAdrPath = "docs/adr/0002-adopt-staged-diff-queue.md";
            assertEquals(expectedAdrPath, draftJson.path("path").asText());
            assertFalse(Files.exists(repoRoot.resolve(expectedAdrPath)), "Staging ADR draft must not write disk");

            List<StagedDiffProposal> diffs = manager.listDiffs();
            assertEquals(1, diffs.size());
            String adrDiffId = diffs.get(0).id();

            // Approve staged ADR diff -> writes confined docs/adr/0002-...md
            AcpSessionManager.DiffResolutionOutcome approveOutcome = manager.approveDiff(
                adrDiffId,
                Optional.empty(),
                _ -> {}
            );
            assertTrue(approveOutcome.found() && approveOutcome.ok(), "Approving ADR diff must succeed");
            assertTrue(Files.exists(repoRoot.resolve(expectedAdrPath)));
            assertArrayEquals(jsonBefore, Files.readAllBytes(jsonPath));

            // Stage and reject a DSL diff -> workspace.dsl remains unchanged
            StagedDiffProposal rejectedDsl = new StagedDiffProposal(
                "diff-dsl-reject",
                "docs/architecture/workspace.dsl",
                "dsl",
                MINIMAL_DSL,
                MINIMAL_DSL.replace("REST API", "GraphQL API"),
                "--- a/docs/architecture/workspace.dsl\n+++ b/docs/architecture/workspace.dsl\n",
                1,
                1,
                "pending"
            );
            manager.stageProposal(rejectedDsl);
            AcpSessionManager.DiffResolutionOutcome rejectOutcome = manager.rejectDiff("diff-dsl-reject", "Keep REST");
            assertTrue(rejectOutcome.found() && rejectOutcome.ok());
            assertEquals(MINIMAL_DSL, Files.readString(dslPath, StandardCharsets.UTF_8));

            // Verify WS envelopes were emitted
            assertTrue(wsEvents.stream().anyMatch(e -> e.contains("\"diff_proposed\"")));
            assertTrue(wsEvents.stream().anyMatch(e -> e.contains("\"diff_resolved\"")));
        }
    }

    @Test
    @DisplayName("ChaldeasServer handles missing diff IDs, blank ADR titles, and unstarted prompt requests cleanly")
    void serverEndpointsReturnStructuredClientErrors(@TempDir Path repoRoot) throws Exception {
        setupRepo(repoRoot);

        try (ChaldeasServer server = new ChaldeasServer(repoRoot, "127.0.0.1", 0, null, null)) {
            int port = server.start();
            String baseUrl = "http://127.0.0.1:" + port;
            HttpClient http = HttpClient.newHttpClient();

            HttpResponse<String> sess = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/session")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            );
            String token = MAPPER.readTree(sess.body()).path("token").asText();

            // Missing diff ID -> 404
            HttpResponse<String> missingApprove = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/diffs/does-not-exist/approve"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(404, missingApprove.statusCode());

            // Blank ADR title -> 400
            HttpResponse<String> blankAdr = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/adr/draft"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(Map.of("title", "   "))))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(400, blankAdr.statusCode());

            // Prompt without active session -> 400
            HttpResponse<String> noSessionPrompt = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/acp/prompt"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(Map.of("prompt", "hi"))))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(400, noSessionPrompt.statusCode());

            // Cancel without active session -> 200 with cancelled=false
            HttpResponse<String> noSessionCancel = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/acp/cancel"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, noSessionCancel.statusCode());
            assertFalse(MAPPER.readTree(noSessionCancel.body()).path("cancelled").asBoolean(true));
        }
    }
}
