package chaldeas.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StructurizrBridgeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void parsesDogfoodingWorkspaceAndPreservesManualLayoutAcrossDslEdits(@TempDir Path tempDir) throws Exception {
        Path dogfoodDsl = Path.of("../docs/architecture/workspace.dsl").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(dogfoodDsl), "Dogfooding workspace.dsl should exist: " + dogfoodDsl);
        String dsl = Files.readString(dogfoodDsl, StandardCharsets.UTF_8);

        String snapJson = StructurizrBridge.parseDslAndMergeLayout(dsl, null, dogfoodDsl.toString());
        JsonNode snap = MAPPER.readTree(snapJson);
        assertEquals("Chaldeas", snap.path("workspaceName").asText());
        assertEquals(3, snap.path("views").size());

        JsonNode sysCtx = findView(snap, "SystemContext");
        JsonNode containers = findView(snap, "Containers");
        JsonNode components = findView(snap, "CoreComponents");
        assertNotNull(sysCtx);
        assertNotNull(containers);
        assertNotNull(components);

        // Verify drilldown and parent hierarchy
        assertEquals("SystemContext", containers.path("parentViewKey").asText());
        assertEquals("Containers", components.path("parentViewKey").asText());

        String chaldeasSysId = findNodeByName(sysCtx, "Chaldeas Platform").path("id").asText();
        assertEquals("Containers", findNodeByName(sysCtx, "Chaldeas Platform").path("drilldownViewKey").asText());
        assertEquals("CoreComponents", findNodeByName(containers, "NGJ Domain Core (:core)").path("drilldownViewKey").asText());

        // Apply manual layout update for SystemContext
        String layoutUpdate = """
            {
              "viewKey": "SystemContext",
              "nodes": [
                { "id": "%s", "x": 420.0, "y": 280.0 }
              ],
              "edges": []
            }
            """.formatted(chaldeasSysId);
        String savedWorkspaceJson = StructurizrBridge.applyLayoutUpdate(dsl, null, dogfoodDsl.toString(), layoutUpdate);
        assertTrue(savedWorkspaceJson.contains("\"x\" : 420") || savedWorkspaceJson.contains("\"x\":420"),
            "Serialized Structurizr workspace.json should retain x=420");

        // Edit DSL (change description) and verify manual coordinate is preserved
        String editedDsl = dsl.replace(
            "Edits Structurizr DSL, drags layouts visually, reviews diffs and ADRs.",
            "Edited description in DSL without breaking manual layout."
        );
        String mergedJson = StructurizrBridge.parseDslAndMergeLayout(editedDsl, savedWorkspaceJson, dogfoodDsl.toString());
        JsonNode mergedNode = findNodeByName(findView(MAPPER.readTree(mergedJson), "SystemContext"), "Chaldeas Platform");
        assertTrue(mergedNode.path("hasManualPos").asBoolean(), "Manual layout flag must survive DSL edit");
        assertEquals(420.0, mergedNode.path("x").asDouble(), 0.01);
        assertEquals(280.0, mergedNode.path("y").asDouble(), 0.01);

        // Reset layout clears manual position
        String resetJson = StructurizrBridge.resetViewLayout(editedDsl, savedWorkspaceJson, dogfoodDsl.toString(), "SystemContext");
        String afterResetSnap = StructurizrBridge.parseDslAndMergeLayout(editedDsl, resetJson, dogfoodDsl.toString());
        JsonNode afterResetNode = findNodeByName(findView(MAPPER.readTree(afterResetSnap), "SystemContext"), "Chaldeas Platform");
        assertFalse(afterResetNode.path("hasManualPos").asBoolean(), "Reset view should clear manual position");
    }

    @Test
    void confinedFileBridgeBlocksPathTraversal(@TempDir Path repoRoot) throws Exception {
        ConfinedFileBridge.writeFile(repoRoot.toString(), "docs/architecture/test.txt", "ok");
        assertEquals("ok", ConfinedFileBridge.readRequiredFile(repoRoot.toString(), "docs/architecture/test.txt"));
        assertNull(ConfinedFileBridge.readOptionalFile(repoRoot.toString(), "docs/architecture/missing.json"));

        assertThrows(SecurityException.class, () ->
            ConfinedFileBridge.readOptionalFile(repoRoot.toString(), "../outside.txt"));
        assertThrows(SecurityException.class, () ->
            ConfinedFileBridge.writeFile(repoRoot.toString(), "../../escape.txt", "nope"));
    }

    private static JsonNode findView(JsonNode snapshot, String key) {
        for (JsonNode v : snapshot.path("views")) {
            if (key.equals(v.path("key").asText())) return v;
        }
        return null;
    }

    private static JsonNode findNodeByName(JsonNode view, String name) {
        for (JsonNode n : view.path("nodes")) {
            if (name.equals(n.path("name").asText())) return n;
        }
        fail("Node not found: " + name);
        return null;
    }
}
