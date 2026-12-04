package chaldeas.oracle;

import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.saveLayout$Fn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import yame.runtime.UntrustedValue;
import yame.runtime.ValidatedValue;
import yame.runtime.ValidationError;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Clean-room spec-derived oracle test suite for :core YAME ContextEngine and IFC validation.
 * Covers [AC-1] (CORE-CONTEXT-01) and [AC-2] (CORE-IFC-VALIDATION-01).
 */
class Phase3aContextCoreOracleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DSL_REL = "docs/architecture/workspace.dsl";
    private static final String JSON_REL = "docs/architecture/workspace.json";

    // =========================================================================
    // [AC-1] CORE-CONTEXT-01: validateDsl, inspectWorkspace, getWorkspaceSummary,
    //        and getSelectionContext (1-based excerpts, neighbors, ADR links,
    //        includeAdrContent toggle, violations, promptSummary, unknown viewKey)
    // =========================================================================

    @Test
    @DisplayName("[AC-1] validateDsl and inspectWorkspace validate in-memory without mutating disk")
    void ac1_validateDslAndInspectWorkspaceInMemoryOnly(@TempDir Path repoRoot) throws Exception {
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);
        byte[] dslBefore = Files.readAllBytes(fixture.repoDsl);
        byte[] jsonBefore = Files.readAllBytes(fixture.repoJson);

        // 1. validateDsl with valid DSL
        String validJson = unwrapOkString(invokeService(
            "validateDsl",
            new Class<?>[]{String.class, String.class, String.class, UntrustedValue.class},
            repoRoot.toString(), JSON_REL, fixture.repoDsl.toString(), UntrustedValue.of(fixture.originalDsl)
        ));
        JsonNode validRes = MAPPER.readTree(validJson);
        assertTrue(validRes.path("valid").asBoolean(), "Valid DSL must return valid=true");
        assertTrue(isNullOrMissing(validRes.path("parseError")), "Valid DSL must have null/empty parseError");
        assertEquals("Chaldeas", validRes.path("workspaceName").asText());
        assertEquals(5, validRes.path("viewCount").asInt());
        assertEquals(validRes.path("violations").size(), validRes.path("violationCount").asInt());

        // 2. validateDsl with syntactically broken DSL
        String brokenDsl = "workspace \"Broken\" {\n  model {\n    a = softwareSystem\n";
        String brokenJson = unwrapOkString(invokeService(
            "validateDsl",
            new Class<?>[]{String.class, String.class, String.class, UntrustedValue.class},
            repoRoot.toString(), JSON_REL, fixture.repoDsl.toString(), UntrustedValue.of(brokenDsl)
        ));
        JsonNode brokenRes = MAPPER.readTree(brokenJson);
        assertFalse(brokenRes.path("valid").asBoolean(), "Broken DSL must return valid=false");
        assertFalse(brokenRes.path("parseError").asText("").isBlank(),
            "Broken DSL must report non-blank parseError");

        // 3. inspectWorkspace on repo DSL (Optional.empty())
        String repoInspJson = unwrapOkString(invokeService(
            "inspectWorkspace",
            new Class<?>[]{String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), Optional.empty()
        ));
        JsonNode repoInsp = MAPPER.readTree(repoInspJson);
        assertTrue(repoInsp.path("valid").asBoolean());
        assertEquals("Chaldeas", repoInsp.path("workspaceName").asText());
        assertSummaryMatchesViolations(repoInsp.path("summary"), repoInsp.path("violations"));

        // 4. inspectWorkspace on candidate DSL with missing descriptions (Optional.of(UntrustedValue))
        String undocumentedCandidateDsl = """
            workspace "CandidateInsp" "Candidate Workspace" {
                model {
                    user = person "User"
                    undocSys = softwareSystem "Undocumented System"
                    user -> undocSys
                }
                views {
                    systemContext undocSys "SysCtx" {
                        include *
                        autoLayout lr
                    }
                }
            }
            """;
        String candInspJson = unwrapOkString(invokeService(
            "inspectWorkspace",
            new Class<?>[]{String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(),
            Optional.of(UntrustedValue.of(undocumentedCandidateDsl))
        ));
        JsonNode candInsp = MAPPER.readTree(candInspJson);
        assertTrue(candInsp.path("valid").asBoolean());
        assertEquals("CandidateInsp", candInsp.path("workspaceName").asText());
        assertSummaryMatchesViolations(candInsp.path("summary"), candInsp.path("violations"));
        assertTrue(candInsp.path("summary").path("total").asInt() > 0,
            "Undocumented candidate DSL must yield inspection violations");
        assertTrue(candInsp.path("violations").size() > 0);

        // 5. inspectWorkspace on broken candidate DSL
        String badCandJson = unwrapOkString(invokeService(
            "inspectWorkspace",
            new Class<?>[]{String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(),
            Optional.of(UntrustedValue.of("workspace { bad_syntax"))
        ));
        JsonNode badCand = MAPPER.readTree(badCandJson);
        assertFalse(badCand.path("valid").asBoolean());
        assertFalse(badCand.path("parseError").asText("").isBlank());

        assertArrayEquals(dslBefore, Files.readAllBytes(fixture.repoDsl),
            "validateDsl/inspectWorkspace must never touch workspace.dsl on disk");
        assertArrayEquals(jsonBefore, Files.readAllBytes(fixture.repoJson),
            "validateDsl/inspectWorkspace must never touch workspace.json on disk");
    }

    @Test
    @DisplayName("[AC-1] getWorkspaceSummary and getSelectionContext produce bounded excerpts, neighbors, ADR links, violations, and promptSummary")
    void ac1_workspaceSummaryAndSelectionContextBehavior(@TempDir Path repoRoot) throws Exception {
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);
        String[] dslLines = fixture.originalDsl.split("\\r?\\n", -1);

        // 1. getWorkspaceSummary
        String summaryJson = unwrapOkString(invokeService(
            "getWorkspaceSummary",
            new Class<?>[]{String.class, String.class, String.class, String.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString()
        ));
        JsonNode summary = MAPPER.readTree(summaryJson);
        assertEquals("Chaldeas", summary.path("workspaceName").asText());
        assertFalse(summary.path("workspaceDescription").asText("").isBlank());
        assertEquals(5, summary.path("views").size());
        assertTrue(containsFieldValue(summary.path("views"), "key", "Containers"));
        assertTrue(containsFieldValue(summary.path("views"), "key", "CoreComponents"));
        assertTrue(summary.path("viewLinks").isArray() && summary.path("viewLinks").size() >= 1);
        assertTrue(summary.path("elementLinks").isArray() && summary.path("elementLinks").size() >= 1);
        assertTrue(summary.path("violationSummary").has("total"));
        assertTrue(summary.path("violationSummary").has("error"));
        assertTrue(summary.path("violationSummary").has("warning"));
        assertTrue(summary.path("violationSummary").has("info"));

        // Discover actual Structurizr graph IDs via Phase 1 loadWorkspace$Fn
        JsonNode containersGraph = loadGraph(repoRoot, fixture.repoDsl, "Containers");
        String ngjCoreId = findNodeIdByName(containersGraph, "YAME Domain Core (:core)");
        String hostAdaptersId = findNodeIdByName(containersGraph, "Structurizr Host Adapters (:host-adapters)");
        String ngjToAdaptersEdgeId = findEdgeId(containersGraph, ngjCoreId, hostAdaptersId);

        // 2. getSelectionContext on ngjCore with includeAdrContent=true
        String reqWithAdrJson = MAPPER.writeValueAsString(Map.of(
            "viewKey", "Containers",
            "nodeIds", List.of(ngjCoreId),
            "edgeIds", List.of(),
            "includeAdrContent", true
        ));
        String ctxWithAdrRaw = unwrapOkString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), reqWithAdrJson, Optional.empty()
        ));
        JsonNode ctxWithAdr = MAPPER.readTree(ctxWithAdrRaw);
        assertEquals("Chaldeas", ctxWithAdr.path("workspaceName").asText());
        assertEquals("Containers", ctxWithAdr.path("viewKey").asText());
        assertEquals("Container", ctxWithAdr.path("viewType").asText());
        assertFalse(ctxWithAdr.path("viewTitle").asText("").isBlank());

        assertEquals(1, ctxWithAdr.path("selectedNodes").size());
        JsonNode selectedNgj = ctxWithAdr.path("selectedNodes").get(0);
        assertEquals(ngjCoreId, selectedNgj.path("id").asText());
        assertEquals("YAME Domain Core (:core)", selectedNgj.path("name").asText());
        assertEquals("CoreComponents", selectedNgj.path("drilldownViewKey").asText());

        // Incoming and outgoing neighbor relations
        assertTrue(ctxWithAdr.path("incomingRelations").size() >= 1,
            "ngjCore must have incoming relation from localServer");
        assertTrue(anyFieldContains(ctxWithAdr.path("incomingRelations"), "peerName", "Local JVM Server"),
            "Incoming relations should include Local JVM Server (:server)");
        assertTrue(ctxWithAdr.path("outgoingRelations").size() >= 1,
            "ngjCore must have outgoing relation to hostAdapters");
        assertTrue(anyFieldContains(ctxWithAdr.path("outgoingRelations"), "peerName", "Structurizr Host Adapters"),
            "Outgoing relations should include Structurizr Host Adapters (:host-adapters)");

        // 1-based bounded DSL excerpts matching exact lines of workspace.dsl
        JsonNode excerpts = ctxWithAdr.path("dslExcerpts");
        assertTrue(excerpts.isArray() && excerpts.size() >= 1, "dslExcerpts must be non-empty");
        int totalExcerptLines = 0;
        int totalExcerptChars = 0;
        boolean matchedNgjDef = false;
        for (JsonNode ex : excerpts) {
            int start = ex.path("startLine").asInt();
            int end = ex.path("endLine").asInt();
            String content = ex.path("content").asText();
            assertTrue(start >= 1, "startLine must be 1-based (>= 1), got " + start);
            assertTrue(end >= start, "endLine must be >= startLine");
            assertTrue(end <= dslLines.length, "endLine must not exceed DSL line count");
            String expectedSlice = joinLines1Based(dslLines, start, end);
            assertEquals(expectedSlice, content.replace("\r\n", "\n"),
                "DslExcerpt content must match exact 1-based line slice [" + start + ".." + end + "]");
            if (content.contains("ngjCore = container \"YAME Domain Core (:core)\"")) {
                matchedNgjDef = true;
            }
            totalExcerptLines += (end - start + 1);
            totalExcerptChars += content.length();
        }
        assertTrue(matchedNgjDef, "dslExcerpts must contain ngjCore definition block");
        assertTrue(totalExcerptLines <= 120, "Merged dslExcerpts must be bounded <= 120 lines");
        assertTrue(totalExcerptChars <= 4000, "Merged dslExcerpts must be bounded <= 4000 chars");

        // Linked docs (deduplicated) + ADR content toggle true
        JsonNode linkedWithContent = ctxWithAdr.path("linkedDocs");
        assertTrue(linkedWithContent.size() >= 2, "Must link both ADR-0001 and overview spec");
        assertNoDuplicateFieldValues(linkedWithContent, "path");
        JsonNode adr0001 = findItemByField(linkedWithContent, "path", "docs/adr/0001-single-jvm-ngj-architecture.md");
        assertEquals("Accepted", adr0001.path("adrStatus").asText());
        assertFalse(adr0001.path("matchReason").asText("").isBlank());
        assertFalse(adr0001.path("content").asText("").isBlank(),
            "includeAdrContent=true must populate ADR content");
        assertTrue(containsFieldValue(linkedWithContent, "path", "docs/specs/01-overview.md"));

        String promptSummary = ctxWithAdr.path("promptSummary").asText();
        assertFalse(promptSummary.isBlank(), "promptSummary must be non-empty");
        assertTrue(promptSummary.contains("Containers"), "promptSummary should mention active viewKey");
        assertTrue(promptSummary.contains("YAME Domain Core (:core)"), "promptSummary should mention selected node");

        // 3. includeAdrContent=false omits content while keeping metadata links
        String reqNoAdrJson = MAPPER.writeValueAsString(Map.of(
            "viewKey", "Containers",
            "nodeIds", List.of(ngjCoreId),
            "edgeIds", List.of(),
            "includeAdrContent", false
        ));
        JsonNode ctxNoAdr = MAPPER.readTree(unwrapOkString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), reqNoAdrJson, Optional.empty()
        )));
        JsonNode linkedNoContent = ctxNoAdr.path("linkedDocs");
        JsonNode adrNoContent = findItemByField(linkedNoContent, "path", "docs/adr/0001-single-jvm-ngj-architecture.md");
        assertEquals("Accepted", adrNoContent.path("adrStatus").asText());
        for (JsonNode doc : linkedNoContent) {
            assertTrue(isNullOrMissing(doc.path("content")),
                "includeAdrContent=false must omit content for " + doc.path("path").asText());
        }

        // 4. Hierarchical DSL ID matching (chaldeas.ngjCore.layoutEngine -> ADR-0002)
        JsonNode componentsGraph = loadGraph(repoRoot, fixture.repoDsl, "CoreComponents");
        String layoutEngineId = findNodeIdByName(componentsGraph, "Pure Layout & Hierarchy Engine");
        String compReqJson = MAPPER.writeValueAsString(Map.of(
            "viewKey", "CoreComponents",
            "nodeIds", List.of(layoutEngineId),
            "edgeIds", List.of(),
            "includeAdrContent", true
        ));
        JsonNode compCtx = MAPPER.readTree(unwrapOkString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), compReqJson, Optional.empty()
        )));
        JsonNode adr0002 = findItemByField(compCtx.path("linkedDocs"), "path", "docs/adr/0002-core-context-component.md");
        assertEquals("Proposed", adr0002.path("adrStatus").asText());
        assertTrue(adr0002.path("content").asText().contains("Context Engine Pure Extraction"));

        // 5. Edge selection context
        String edgeReqJson = MAPPER.writeValueAsString(Map.of(
            "viewKey", "Containers",
            "nodeIds", List.of(),
            "edgeIds", List.of(ngjToAdaptersEdgeId),
            "includeAdrContent", false
        ));
        JsonNode edgeCtx = MAPPER.readTree(unwrapOkString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), edgeReqJson, Optional.empty()
        )));
        assertEquals(1, edgeCtx.path("selectedEdges").size());
        JsonNode selEdge = edgeCtx.path("selectedEdges").get(0);
        assertEquals(ngjToAdaptersEdgeId, selEdge.path("id").asText());
        assertTrue(selEdge.path("sourceName").asText().contains("YAME Domain Core"));
        assertTrue(selEdge.path("targetName").asText().contains("Structurizr Host Adapters"));
        assertTrue(edgeCtx.path("dslExcerpts").size() >= 1);

        // 6. Candidate DSL override surfaces relevant violations for selected element
        String candidateWithViolation = """
            workspace "ViolationDemo" "Demo" {
                !identifiers hierarchical
                model {
                    user = person "User" "End user"
                    sys = softwareSystem "Demo System" "Demo system" {
                        goodSvc = container "Good Service" "Well-documented service" "Java 25"
                        bareSvc = container "Bare Service"
                    }
                    user -> sys.goodSvc "Uses" "HTTPS"
                    sys.goodSvc -> sys.bareSvc "Calls" "JSON"
                }
                views {
                    container sys "DemoContainers" {
                        include *
                        autoLayout lr
                    }
                }
            }
            """;
        String previewRaw = unwrapOkString(invokeService(
            "previewDsl",
            new Class<?>[]{String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), JSON_REL, fixture.repoDsl.toString(), candidateWithViolation, Optional.of("DemoContainers")
        ));
        JsonNode demoGraph = MAPPER.readTree(previewRaw).path("activeGraph");
        String bareSvcId = findNodeIdByName(demoGraph, "Bare Service");
        String candCtxReq = MAPPER.writeValueAsString(Map.of(
            "viewKey", "DemoContainers",
            "nodeIds", List.of(bareSvcId),
            "edgeIds", List.of(),
            "includeAdrContent", false
        ));
        JsonNode bareCtx = MAPPER.readTree(unwrapOkString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), candCtxReq,
            Optional.of(UntrustedValue.of(candidateWithViolation))
        )));
        assertTrue(bareCtx.path("violations").size() > 0,
            "Selecting Bare Service (missing description/technology) must surface relevant inspection violations");

        // 7. Unknown and blank viewKey must fail cleanly with Err
        String unknownViewReq = MAPPER.writeValueAsString(Map.of(
            "viewKey", "NonExistentView",
            "nodeIds", List.of(),
            "edgeIds", List.of()
        ));
        String unknownErr = unwrapErrString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), unknownViewReq, Optional.empty()
        ));
        assertFalse(unknownErr.isBlank());

        String blankViewReq = MAPPER.writeValueAsString(Map.of(
            "viewKey", "   ",
            "nodeIds", List.of(),
            "edgeIds", List.of()
        ));
        String blankErr = unwrapErrString(invokeService(
            "getSelectionContext",
            new Class<?>[]{String.class, String.class, String.class, String.class, String.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), blankViewReq, Optional.empty()
        ));
        assertFalse(blankErr.isBlank());
    }

    // =========================================================================
    // [AC-2] CORE-IFC-VALIDATION-01: Untrusted<String> -> Validated<String>
    //        / ValidationError gates and workspace.json preservation
    // =========================================================================

    @Test
    @DisplayName("[AC-2] Boundary validators reject invalid untrusted inputs and saveUntrustedDsl/Doc enforce confinement & layout separation")
    void ac2_untrustedValidatedIfcGatesAndSafePersistence(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Files.createDirectories(repoRoot);
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        // Save manual layout so workspace.json has real manual coordinates
        JsonNode containersGraph = loadGraph(repoRoot, fixture.repoDsl, "Containers");
        String firstNodeId = containersGraph.path("nodes").get(0).path("id").asText();
        String layoutReq = """
            {
              "viewKey": "Containers",
              "nodes": [ { "id": "%s", "x": 420.0, "y": 240.0 } ],
              "edges": []
            }
            """.formatted(firstNodeId);
        unwrapOkString(saveLayout$Fn.invoke(
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), layoutReq
        ));
        byte[] layoutBytesBefore = Files.readAllBytes(fixture.repoJson);
        byte[] dslBytesBefore = Files.readAllBytes(fixture.repoDsl);
        String existingJsonText = Files.readString(fixture.repoJson, StandardCharsets.UTF_8);

        // 1. validateDslSyntax: Untrusted<String> -> Result<Validated<String>, ValidationError>
        Object validDslGate = invokeService(
            "validateDslSyntax",
            new Class<?>[]{String.class, Optional.class, UntrustedValue.class, Optional.class},
            fixture.repoDsl.toString(), Optional.of(existingJsonText),
            UntrustedValue.of(fixture.originalDsl), Optional.of("Containers")
        );
        ValidatedValue<?> validatedDsl = assertInstanceOf(ValidatedValue.class, unwrapOkObject(validDslGate));
        assertEquals(fixture.originalDsl, validatedDsl.value());

        for (String badDsl : List.of("", "   \n\t ", "workspace \"Broken\" { invalid")) {
            Object badGate = invokeService(
                "validateDslSyntax",
                new Class<?>[]{String.class, Optional.class, UntrustedValue.class, Optional.class},
                fixture.repoDsl.toString(), Optional.of(existingJsonText),
                UntrustedValue.of(badDsl), Optional.empty()
            );
            ValidationError err = assertInstanceOf(ValidationError.class, unwrapErrObject(badGate));
            assertFalse(err.code().isBlank());
            assertFalse(err.message().isBlank());
        }

        // 2. validateDocPath: Untrusted<String> -> Result<Validated<String>, ValidationError>
        Object goodPathGate = invokeService(
            "validateDocPath",
            new Class<?>[]{UntrustedValue.class},
            UntrustedValue.of("docs/specs/new-doc.md")
        );
        ValidatedValue<?> validatedPath = assertInstanceOf(ValidatedValue.class, unwrapOkObject(goodPathGate));
        assertEquals("docs/specs/new-doc.md", validatedPath.value());

        for (String badPath : List.of(
            "../escape.md",
            "/etc/passwd",
            "README.md",
            "docs/bad.txt",
            "docs/specs/../escape.md",
            "   ",
            "docs/specs/nul\u0000.md"
        )) {
            Object badPathGate = invokeService(
                "validateDocPath",
                new Class<?>[]{UntrustedValue.class},
                UntrustedValue.of(badPath)
            );
            ValidationError err = assertInstanceOf(ValidationError.class, unwrapErrObject(badPathGate));
            assertFalse(err.code().isBlank(), "Expected non-blank code for rejected path: " + badPath);
            assertFalse(err.message().isBlank(), "Expected non-blank message for rejected path: " + badPath);
        }

        // 3. validateDocContent: Untrusted<String> -> Result<Validated<String>, ValidationError>
        Object goodContentGate = invokeService(
            "validateDocContent",
            new Class<?>[]{UntrustedValue.class},
            UntrustedValue.of("# Valid Spec\n\nContent line.\n")
        );
        ValidatedValue<?> validatedContent = assertInstanceOf(ValidatedValue.class, unwrapOkObject(goodContentGate));
        assertEquals("# Valid Spec\n\nContent line.\n", validatedContent.value());

        for (String badContent : List.of("", "   \t\n ", "a\u0000b")) {
            Object badContentGate = invokeService(
                "validateDocContent",
                new Class<?>[]{UntrustedValue.class},
                UntrustedValue.of(badContent)
            );
            ValidationError err = assertInstanceOf(ValidationError.class, unwrapErrObject(badContentGate));
            assertFalse(err.code().isBlank());
            assertFalse(err.message().isBlank());
        }

        // 4. saveUntrustedDsl rejects empty/broken DSL without touching workspace.dsl or workspace.json
        for (String badDsl : List.of("", "   ", "workspace { broken_syntax")) {
            String err = unwrapErrString(invokeService(
                "saveUntrustedDsl",
                new Class<?>[]{String.class, String.class, String.class, String.class, UntrustedValue.class, Optional.class},
                repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(),
                UntrustedValue.of(badDsl), Optional.empty()
            ));
            assertFalse(err.isBlank());
            assertArrayEquals(dslBytesBefore, Files.readAllBytes(fixture.repoDsl),
                "Invalid saveUntrustedDsl must not overwrite workspace.dsl");
            assertArrayEquals(layoutBytesBefore, Files.readAllBytes(fixture.repoJson),
                "Invalid saveUntrustedDsl must never modify workspace.json");
        }

        // 5. saveUntrustedDsl saves valid modified DSL while NEVER mutating workspace.json
        String modifiedDsl = fixture.originalDsl.replace("Value records, enums", "Validated value records, enums");
        assertNotEquals(fixture.originalDsl, modifiedDsl);
        unwrapOkString(invokeService(
            "saveUntrustedDsl",
            new Class<?>[]{String.class, String.class, String.class, String.class, UntrustedValue.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(),
            UntrustedValue.of(modifiedDsl), Optional.of("CoreComponents")
        ));
        assertEquals(modifiedDsl, Files.readString(fixture.repoDsl, StandardCharsets.UTF_8),
            "saveUntrustedDsl must persist validated DSL to workspace.dsl");
        assertArrayEquals(layoutBytesBefore, Files.readAllBytes(fixture.repoJson),
            "saveUntrustedDsl must NEVER mutate workspace.json (byte-for-byte identical)");

        // 6. saveUntrustedDoc rejects traversal, outside-docs, non-.md, blank, NUL-byte, and symlink escape
        Path outsideSecret = tempParent.resolve("outside-secret.md");
        Files.writeString(outsideSecret, "DO_NOT_TOUCH", StandardCharsets.UTF_8);
        Path symlinkPath = repoRoot.resolve("docs/specs/symlink-escape.md");
        Files.createSymbolicLink(symlinkPath, outsideSecret);
        Path readme = repoRoot.resolve("README.md");
        Files.writeString(readme, "ORIGINAL_README", StandardCharsets.UTF_8);

        for (String[] invalidDocCase : new String[][]{
            {"../escape.md", "# Escape\n"},
            {"/etc/passwd", "# Root\n"},
            {"README.md", "# Hijacked\n"},
            {"docs/bad.txt", "# Not markdown\n"},
            {"docs/specs/symlink-escape.md", "# Symlink Overwrite\n"},
            {"docs/specs/blank.md", "   \n\t "},
            {"docs/specs/nul.md", "# Nul\na\u0000b"}
        }) {
            String err = unwrapErrString(invokeService(
                "saveUntrustedDoc",
                new Class<?>[]{String.class, UntrustedValue.class, UntrustedValue.class},
                repoRoot.toString(), UntrustedValue.of(invalidDocCase[0]), UntrustedValue.of(invalidDocCase[1])
            ));
            assertFalse(err.isBlank(), "Expected rejection for " + invalidDocCase[0]);
        }

        assertFalse(Files.exists(tempParent.resolve("escape.md")), "../escape.md must not be written");
        assertFalse(Files.exists(repoRoot.resolve("docs/bad.txt")), "docs/bad.txt must not be written");
        assertFalse(Files.exists(repoRoot.resolve("docs/specs/blank.md")), "blank.md must not be written");
        assertFalse(Files.exists(repoRoot.resolve("docs/specs/nul.md")), "nul.md must not be written");
        assertEquals("ORIGINAL_README", Files.readString(readme, StandardCharsets.UTF_8));
        assertEquals("DO_NOT_TOUCH", Files.readString(outsideSecret, StandardCharsets.UTF_8));

        // 7. saveUntrustedDoc succeeds on valid docs/specs/new-doc.md
        String newDocContent = "# New Spec\n\n:::c4-view{key=\"Containers\"}\n";
        String savedDocJson = unwrapOkString(invokeService(
            "saveUntrustedDoc",
            new Class<?>[]{String.class, UntrustedValue.class, UntrustedValue.class},
            repoRoot.toString(), UntrustedValue.of("docs/specs/new-doc.md"), UntrustedValue.of(newDocContent)
        ));
        JsonNode savedDoc = MAPPER.readTree(savedDocJson);
        assertEquals("docs/specs/new-doc.md", savedDoc.path("path").asText());
        assertEquals("New Spec", savedDoc.path("title").asText());
        assertEquals(newDocContent, Files.readString(repoRoot.resolve("docs/specs/new-doc.md"), StandardCharsets.UTF_8));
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

        Path adr2 = repoRoot.resolve("docs/adr/0002-core-context-component.md");
        Files.writeString(adr2, """
            # ADR-0002: Context Engine Pure Extraction

            - **Status**: Proposed
            - **Date**: 2026-12-04
            - **Related Views**: `CoreComponents`
            - **Related Elements**: `chaldeas.ngjCore.layoutEngine`

            ## Context

            Pure context extraction keeps YAME core decoupled from host adapters.
            """, StandardCharsets.UTF_8);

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
        String loadedRaw = unwrapOkString(loadWorkspace$Fn.invoke(
            repoRoot.toString(), DSL_REL, JSON_REL, repoDsl.toString(), Optional.of(viewKey)
        ));
        return MAPPER.readTree(loadedRaw).path("state").path("activeGraph");
    }

    private static Object invokeService(String fnName, Class<?>[] paramTypes, Object... args) {
        String fqcn = "chaldeas.core.service." + fnName + "$Fn";
        Class<?> fnClass;
        try {
            fnClass = Class.forName(fqcn);
        } catch (ClassNotFoundException e) {
            return fail("Expected YAME compiled function class " + fqcn + " to exist", e);
        }
        Method invokeMethod;
        try {
            invokeMethod = fnClass.getMethod("invoke", paramTypes);
        } catch (NoSuchMethodException e) {
            List<String> actualSigs = new ArrayList<>();
            for (Method m : fnClass.getMethods()) {
                if ("invoke".equals(m.getName())) {
                    actualSigs.add(m.toString());
                }
            }
            return fail("Expected " + fqcn + ".invoke(" + formatTypes(paramTypes) + "), found: " + actualSigs, e);
        }
        try {
            return invokeMethod.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof AssertionError ae) {
                throw ae;
            }
            return fail(fqcn + ".invoke threw unexpected exception: " + cause, cause);
        } catch (IllegalAccessException e) {
            return fail("Unable to access " + fqcn + ".invoke", e);
        }
    }

    private static String formatTypes(Class<?>[] types) {
        List<String> names = new ArrayList<>(types.length);
        for (Class<?> t : types) names.add(t.getSimpleName());
        return String.join(", ", names);
    }

    private static Object unwrapOkObject(Object res) {
        assertInstanceOf(Map.Entry.class, res, "Result must be Map.Entry");
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Ok", entry.getKey(), "Expected Ok, got Err: " + entry.getValue());
        return entry.getValue();
    }

    private static Object unwrapErrObject(Object res) {
        assertInstanceOf(Map.Entry.class, res, "Result must be Map.Entry");
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Err", entry.getKey(), "Expected Err, got Ok: " + entry.getValue());
        return entry.getValue();
    }

    private static String unwrapOkString(Object res) {
        Object val = unwrapOkObject(res);
        assertNotNull(val, "Ok value must not be null");
        return val.toString();
    }

    private static String unwrapErrString(Object res) {
        Object val = unwrapErrObject(res);
        assertNotNull(val, "Err value must not be null");
        return val.toString();
    }

    private static void assertSummaryMatchesViolations(JsonNode summary, JsonNode violations) {
        assertTrue(violations.isArray());
        int total = summary.path("total").asInt(-1);
        int error = summary.path("error").asInt(-1);
        int warning = summary.path("warning").asInt(-1);
        int info = summary.path("info").asInt(-1);
        assertEquals(violations.size(), total, "summary.total must equal violations.size()");
        assertTrue(error >= 0 && warning >= 0 && info >= 0);
        assertEquals(total, error + warning + info, "summary severity counts must sum to total");
    }

    private static boolean isNullOrMissing(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull();
    }

    private static String findNodeIdByName(JsonNode graph, String name) {
        for (JsonNode n : graph.path("nodes")) {
            if (name.equals(n.path("name").asText())) return n.path("id").asText();
        }
        fail("Node not found by name: " + name);
        return "";
    }

    private static String findEdgeId(JsonNode graph, String sourceId, String targetId) {
        for (JsonNode e : graph.path("edges")) {
            if (sourceId.equals(e.path("source").asText()) && targetId.equals(e.path("target").asText())) {
                return e.path("id").asText();
            }
        }
        fail("Edge not found from " + sourceId + " to " + targetId);
        return "";
    }

    private static boolean containsFieldValue(JsonNode array, String field, String expected) {
        for (JsonNode item : array) {
            if (expected.equals(item.path(field).asText())) return true;
        }
        return false;
    }

    private static boolean anyFieldContains(JsonNode array, String field, String needle) {
        for (JsonNode item : array) {
            if (item.path(field).asText("").contains(needle)) return true;
        }
        return false;
    }

    private static JsonNode findItemByField(JsonNode array, String field, String expected) {
        for (JsonNode item : array) {
            if (expected.equals(item.path(field).asText())) return item;
        }
        fail("Item not found where " + field + "=" + expected + " in " + array);
        return null;
    }

    private static void assertNoDuplicateFieldValues(JsonNode array, String field) {
        Set<String> seen = new HashSet<>();
        for (JsonNode item : array) {
            String val = item.path(field).asText();
            assertTrue(seen.add(val), "Duplicate entry for " + field + "=" + val);
        }
    }

    private static String joinLines1Based(String[] lines, int startLine, int endLine) {
        StringBuilder sb = new StringBuilder();
        for (int i = startLine - 1; i <= endLine - 1; i++) {
            if (i > startLine - 1) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }
}
