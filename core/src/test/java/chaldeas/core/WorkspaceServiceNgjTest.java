package chaldeas.core;

import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.previewDsl$Fn;
import chaldeas.core.service.resetLayout$Fn;
import chaldeas.core.service.saveDslAndPreview$Fn;
import chaldeas.core.service.saveLayout$Fn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceServiceNgjTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void ngjCoreEndToEndLoadZoomSaveLayoutWithoutTouchingDslAndReset(@TempDir Path repoRoot) throws Exception {
        Path dogfoodDsl = Path.of("../docs/architecture/workspace.dsl").toAbsolutePath().normalize();
        String originalDsl = Files.readString(dogfoodDsl, StandardCharsets.UTF_8);

        String dslRel = "docs/architecture/workspace.dsl";
        String jsonRel = "docs/architecture/workspace.json";
        Path repoDsl = repoRoot.resolve(dslRel);
        Files.createDirectories(repoDsl.getParent());
        Files.writeString(repoDsl, originalDsl, StandardCharsets.UTF_8);

        // 1. Load workspace via compiled NGJ service (CoreComponents view to test 3-level breadcrumbs!)
        String loadedJson = unwrapOk(loadWorkspace$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, repoDsl.toString(), Optional.of("CoreComponents")
        ));
        JsonNode loaded = MAPPER.readTree(loadedJson);
        assertEquals(originalDsl, loaded.path("dsl").asText());

        JsonNode state = loaded.path("state");
        assertEquals("CoreComponents", state.path("activeViewKey").asText());
        assertEquals(3, state.path("views").size());
        assertTrue(state.path("parseTimeMs").asLong() < 500L,
            "Parse + NGJ layout merge should stay under 500ms, was: " + state.path("parseTimeMs").asLong());

        // Verify NGJ pure buildBreadcrumbs() produced full 3-level trail (SystemContext -> Containers -> CoreComponents)
        JsonNode crumbs = state.path("activeGraph").path("breadcrumbs");
        assertEquals(3, crumbs.size());
        assertEquals("SystemContext", crumbs.get(0).path("viewKey").asText());
        assertEquals("Containers", crumbs.get(1).path("viewKey").asText());
        assertEquals("CoreComponents", crumbs.get(2).path("viewKey").asText());

        // Verify fallback coordinates were computed for unpositioned nodes
        JsonNode firstNode = state.path("activeGraph").path("nodes").get(0);
        assertFalse(firstNode.path("manualLayout").asBoolean());
        assertTrue(firstNode.path("x").asDouble() >= 80.0);

        // 2. Save manual layout via NGJ saveLayout() — workspace.dsl MUST remain byte-for-byte untouched!
        String targetNodeId = firstNode.path("id").asText();
        String layoutReqJson = """
            {
              "viewKey": "CoreComponents",
              "nodes": [
                { "id": "%s", "x": 512.4, "y": 333.7 }
              ],
              "edges": []
            }
            """.formatted(targetNodeId);
        String saveLayoutJson = unwrapOk(saveLayout$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, repoDsl.toString(), layoutReqJson
        ));
        JsonNode saveResult = MAPPER.readTree(saveLayoutJson);
        assertTrue(saveResult.path("saved").asBoolean());
        assertEquals(1, saveResult.path("updatedNodeCount").asInt());
        assertTrue(Files.isRegularFile(repoRoot.resolve(jsonRel)), "workspace.json must be created");
        assertEquals(originalDsl, Files.readString(repoDsl, StandardCharsets.UTF_8),
            "Saving layout must NEVER modify workspace.dsl");

        // 3. Preview edited in-memory DSL via NGJ previewDsl() — manual coords snapped to (512, 334) must persist!
        String previewDsl = originalDsl.replace("Value records, enums", "Updated value records, enums");
        String previewJson = unwrapOk(previewDsl$Fn.invoke(
            repoRoot.toString(), jsonRel, repoDsl.toString(), previewDsl, Optional.of("CoreComponents")
        ));
        JsonNode previewNode = findNodeById(MAPPER.readTree(previewJson).path("activeGraph"), targetNodeId);
        assertTrue(previewNode.path("manualLayout").asBoolean());
        assertEquals(512.0, previewNode.path("x").asDouble(), 0.01);
        assertEquals(334.0, previewNode.path("y").asDouble(), 0.01);

        // 4. Invalid DSL in saveDslAndPreview must fail without overwriting disk
        String invalidErr = unwrapErr(saveDslAndPreview$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, repoDsl.toString(), "workspace { broken_syntax", Optional.empty()
        ));
        assertTrue(invalidErr.contains("DSL parse error"));
        assertEquals(originalDsl, Files.readString(repoDsl, StandardCharsets.UTF_8),
            "Invalid DSL save must not corrupt workspace.dsl on disk");

        // 5. Reset layout via NGJ resetLayout() clears manual pin
        String resetStateJson = unwrapOk(resetLayout$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, repoDsl.toString(), "CoreComponents"
        ));
        JsonNode resetNode = findNodeById(MAPPER.readTree(resetStateJson).path("activeGraph"), targetNodeId);
        assertFalse(resetNode.path("manualLayout").asBoolean());
    }

    private static String unwrapOk(Object res) {
        assertInstanceOf(Map.Entry.class, res);
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Ok", entry.getKey(), "Expected Ok, got Err: " + entry.getValue());
        return entry.getValue().toString();
    }

    private static String unwrapErr(Object res) {
        assertInstanceOf(Map.Entry.class, res);
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Err", entry.getKey(), "Expected Err, got Ok: " + entry.getValue());
        return entry.getValue().toString();
    }

    private static JsonNode findNodeById(JsonNode graph, String id) {
        for (JsonNode n : graph.path("nodes")) {
            if (id.equals(n.path("id").asText())) return n;
        }
        fail("Node not found: " + id);
        return null;
    }
}
