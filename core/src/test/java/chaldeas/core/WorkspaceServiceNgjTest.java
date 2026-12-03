package chaldeas.core;

import chaldeas.core.service.loadDoc$Fn;
import chaldeas.core.service.loadDocsCatalog$Fn;
import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.previewDsl$Fn;
import chaldeas.core.service.resetLayout$Fn;
import chaldeas.core.service.saveDoc$Fn;
import chaldeas.core.service.saveDslAndPreview$Fn;
import chaldeas.core.service.saveLayout$Fn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceServiceNgjTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void ngjCoreEndToEndLoadZoomSaveLayoutWithoutTouchingDslAndReset(@TempDir Path repoRoot) throws Exception {
        Path dogfoodDsl = Path.of("../docs/architecture/workspace.dsl").toAbsolutePath().normalize();
        String originalDsl = Files.readString(dogfoodDsl, StandardCharsets.UTF_8);
        Path dogfoodTheme = Path.of("../docs/architecture/themes/cloud-icons.json").toAbsolutePath().normalize();

        String dslRel = "docs/architecture/workspace.dsl";
        String jsonRel = "docs/architecture/workspace.json";
        Path repoDsl = repoRoot.resolve(dslRel);
        Files.createDirectories(repoDsl.getParent());
        Files.writeString(repoDsl, originalDsl, StandardCharsets.UTF_8);

        Path repoTheme = repoRoot.resolve("docs/architecture/themes/cloud-icons.json");
        Files.createDirectories(repoTheme.getParent());
        Files.copy(dogfoodTheme, repoTheme);

        // 1. Load workspace via compiled NGJ service (CoreComponents view to test 3-level breadcrumbs!)
        String loadedJson = unwrapOk(loadWorkspace$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, repoDsl.toString(), Optional.of("CoreComponents")
        ));
        JsonNode loaded = MAPPER.readTree(loadedJson);
        assertEquals(originalDsl, loaded.path("dsl").asText());

        JsonNode state = loaded.path("state");
        assertEquals("CoreComponents", state.path("activeViewKey").asText());
        assertEquals(5, state.path("views").size());
        assertEquals(5, state.path("graphs").size());
        assertTrue(state.path("parseTimeMs").asLong() >= 0L);

        // Verify NGJ pure buildBreadcrumbs() produced full 3-level trail (SystemContext -> Containers -> CoreComponents)
        JsonNode crumbs = state.path("activeGraph").path("breadcrumbs");
        assertEquals(3, crumbs.size());
        assertEquals("SystemContext", crumbs.get(0).path("viewKey").asText());
        assertEquals("Containers", crumbs.get(1).path("viewKey").asText());
        assertEquals("CoreComponents", crumbs.get(2).path("viewKey").asText());

        // Verify Production-Detail nested deployment groups & parent-before-child ordering + warm parse latency < 500ms
        String prodJson = unwrapOk(loadWorkspace$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, repoDsl.toString(), Optional.of("Production-Detail")
        ));
        JsonNode prodState = MAPPER.readTree(prodJson).path("state");
        assertTrue(prodState.path("parseTimeMs").asLong() < 500L,
            "Warm parse + NGJ layout merge should stay under 500ms, was: " + prodState.path("parseTimeMs").asLong());
        JsonNode prodGraph = prodState.path("activeGraph");
        assertEquals("Deployment", prodGraph.path("viewType").asText());
        Map<String, Integer> indexById = new HashMap<>();
        int idx = 0;
        for (JsonNode n : prodGraph.path("nodes")) {
            indexById.put(n.path("id").asText(), idx++);
            if (n.path("isGroup").asBoolean()) {
                assertTrue(n.path("width").asDouble() > 0.0, "Group node width must be positive");
                assertTrue(n.path("height").asDouble() > 0.0, "Group node height must be positive");
            }
        }
        for (JsonNode n : prodGraph.path("nodes")) {
            JsonNode pNode = n.get("parentId");
            if (pNode != null && !pNode.isNull() && !pNode.asText().isEmpty()) {
                String parentId = pNode.asText();
                Integer parentIdx = indexById.get(parentId);
                Integer childIdx = indexById.get(n.path("id").asText());
                assertNotNull(parentIdx, "Parent should exist in graph nodes: " + parentId);
                assertTrue(childIdx > parentIdx,
                    "Child node " + n.path("name").asText() + " must appear after parent " + parentId);
            }
        }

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

        // 3. Preview edited in-memory DSL via NGJ previewDsl() — manual coords snapped to (512, 334) must persist (< 500ms)
        String previewDsl = originalDsl.replace("Value records, enums", "Updated value records, enums");
        String previewJson = unwrapOk(previewDsl$Fn.invoke(
            repoRoot.toString(), jsonRel, repoDsl.toString(), previewDsl, Optional.of("CoreComponents")
        ));
        JsonNode previewState = MAPPER.readTree(previewJson);
        assertTrue(previewState.path("parseTimeMs").asLong() < 500L,
            "Preview DSL roundtrip should stay under 500ms, was: " + previewState.path("parseTimeMs").asLong());
        JsonNode previewNode = findNodeById(previewState.path("activeGraph"), targetNodeId);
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

    @Test
    void ngjDocsEngineParsesEmbedsAdrLifecycleAndBidirectionalLinks(@TempDir Path repoRoot) throws Exception {
        String overviewMd = "# System Overview\n\n:::c4-view{key=\"Production-Detail\" theme=\"cloud\"}\n";
        String adr1Md = """
            # ADR-0001: Arch

            - **Status**: Accepted
            - **Supersedes**: ADR-0003
            - **Related Views**: Production-Detail
            - **Related Elements**: chaldeas
            """;
        String adr3Md = """
            # ADR-0003: Old

            - **Status**: Superseded
            """;

        unwrapOk(saveDoc$Fn.invoke(repoRoot.toString(), "docs/specs/01-overview.md", overviewMd));
        unwrapOk(saveDoc$Fn.invoke(repoRoot.toString(), "docs/adr/0001-arch.md", adr1Md));
        unwrapOk(saveDoc$Fn.invoke(repoRoot.toString(), "docs/adr/0003-old.md", adr3Md));

        JsonNode loadedOverview = MAPPER.readTree(unwrapOk(loadDoc$Fn.invoke(repoRoot.toString(), "docs/specs/01-overview.md")));
        assertEquals("System Overview", loadedOverview.path("title").asText());
        assertEquals(1, loadedOverview.path("embeddedViews").size());
        assertEquals("Production-Detail", loadedOverview.path("embeddedViews").get(0).path("viewKey").asText());
        assertEquals("cloud", loadedOverview.path("embeddedViews").get(0).path("theme").asText());

        JsonNode catalog = MAPPER.readTree(unwrapOk(loadDocsCatalog$Fn.invoke(repoRoot.toString())));
        assertEquals(1, catalog.path("specs").size());
        assertEquals(2, catalog.path("adrs").size());

        JsonNode adr3 = findSummaryByPath(catalog.path("adrs"), "docs/adr/0003-old.md");
        assertEquals("Superseded", adr3.path("adr").path("status").asText());
        assertTrue(containsText(adr3.path("adr").path("supersededBy"), "ADR-0001"),
            "ADR-0003 should automatically infer reverse supersededBy = [ADR-0001]");

        JsonNode prodLink = findByField(catalog.path("viewLinks"), "viewKey", "Production-Detail");
        assertTrue(containsText(prodLink.path("docPaths"), "docs/specs/01-overview.md"));
        assertTrue(containsText(prodLink.path("adrPaths"), "docs/adr/0001-arch.md"));

        JsonNode elemLink = findByField(catalog.path("elementLinks"), "elementKey", "chaldeas");
        assertTrue(containsText(elemLink.path("adrPaths"), "docs/adr/0001-arch.md"));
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

    private static JsonNode findSummaryByPath(JsonNode array, String path) {
        return findByField(array, "path", path);
    }

    private static JsonNode findByField(JsonNode array, String field, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.path(field).asText())) return item;
        }
        fail("Item not found for " + field + "=" + value);
        return null;
    }

    private static boolean containsText(JsonNode array, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.asText())) return true;
        }
        return false;
    }
}
