package chaldeas.core;

import chaldeas.core.context.DslDecl;
import chaldeas.core.context.DslScanIndex;
import chaldeas.core.context.LineInterval;
import chaldeas.core.context.materializeBoundedExcerpts$Fn;
import chaldeas.core.context.mergeIntervals$Fn;
import chaldeas.core.context.scanDslIndex$Fn;
import chaldeas.core.context.summarizeViolations$Fn;
import chaldeas.core.model.DslExcerpt;
import chaldeas.core.model.InspectionSummaryCounts;
import chaldeas.core.model.InspectionViolation;
import chaldeas.core.service.getSelectionContext$Fn;
import chaldeas.core.service.getWorkspaceSummary$Fn;
import chaldeas.core.service.inspectWorkspace$Fn;
import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.saveUntrustedDoc$Fn;
import chaldeas.core.service.saveUntrustedDsl$Fn;
import chaldeas.core.service.validateDocContent$Fn;
import chaldeas.core.service.validateDocPath$Fn;
import chaldeas.core.service.validateDsl$Fn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import yame.runtime.UntrustedValue;
import yame.runtime.ValidatedValue;
import yame.runtime.ValidationError;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ContextEngineTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void summarizeViolationsHandlesCaseInsensitiveSeverities() {
        List<InspectionViolation> violations = List.of(
            new InspectionViolation("error", "T1", "err 1"),
            new InspectionViolation("ERROR", "T2", "err 2"),
            new InspectionViolation("warning", "T3", "warn 1"),
            new InspectionViolation("WARN", "T4", "warn 2"),
            new InspectionViolation("info", "T5", "info 1")
        );

        InspectionSummaryCounts counts = summarizeViolations$Fn.invoke(violations);
        assertEquals(5, counts.total());
        assertEquals(2, counts.error());
        assertEquals(2, counts.warning());
        assertEquals(1, counts.info());
    }

    @Test
    void scanDslIndexTracksHierarchicalIdsAndIgnoresQuotedOrCommentedBraces() {
        String dsl = """
            workspace "Demo" "Desc with { brace } // not comment" {
                model {
                    // fake = container "Ignored" {
                    # another = component "Also Ignored"
                    sys = softwareSystem "My System" "Contains { literal }" {
                        group "Core Group" {
                            api = container "API Service" "Handles {json}" "Java 25" {
                                handler = component "Request Handler" "Routes traffic" "Java"
                            }
                        }
                        db = container "Primary DB" "Stores records" "Postgres"
                    }
                }
            }
            """;

        DslScanIndex index = scanDslIndex$Fn.invoke(dsl);
        assertEquals(4, index.decls().size());

        DslDecl sys = findDecl(index.decls(), "sys");
        assertEquals("sys", sys.fullId());
        assertEquals("My System", sys.name());

        DslDecl api = findDecl(index.decls(), "api");
        assertEquals("sys.api", api.fullId());
        assertEquals("API Service", api.name());

        DslDecl handler = findDecl(index.decls(), "handler");
        assertEquals("sys.api.handler", handler.fullId());
        assertEquals("Request Handler", handler.name());
        assertEquals(handler.lineNo(), handler.endLineNo());

        DslDecl db = findDecl(index.decls(), "db");
        assertEquals("sys.db", db.fullId());
        assertEquals("Primary DB", db.name());
    }

    @Test
    void mergeIntervalsAndMaterializeBoundedExcerptsEnforceLineAndCharLimits() {
        List<LineInterval> raw = List.of(
            new LineInterval(10, 14, "B"),
            new LineInterval(2, 5, "A"),
            new LineInterval(6, 9, "A2"),
            new LineInterval(12, 16, "C")
        );
        List<?> merged = mergeIntervals$Fn.invoke(raw);
        assertEquals(1, merged.size());
        LineInterval only = assertInstanceOf(LineInterval.class, merged.get(0));
        assertEquals(2, only.startLine());
        assertEquals(16, only.endLine());

        List<String> longLines = new ArrayList<>();
        for (int i = 1; i <= 200; i++) {
            longLines.add("line-" + i + "-" + "x".repeat(40));
        }
        List<?> bounded = materializeBoundedExcerpts$Fn.invoke(
            longLines,
            List.of(new LineInterval(1, 200, "Huge"))
        );
        int totalLines = 0;
        int totalChars = 0;
        for (Object item : bounded) {
            DslExcerpt ex = assertInstanceOf(DslExcerpt.class, item);
            totalLines += (ex.endLine() - ex.startLine() + 1);
            totalChars += ex.content().length();
        }
        assertTrue(totalLines <= 120, "Bounded lines must be <= 120, got " + totalLines);
        assertTrue(totalChars <= 4000, "Bounded chars must be <= 4000, got " + totalChars);
        assertTrue(totalLines > 0);
    }

    @Test
    void validateDocPathNormalizesSeparatorsAndRejectsUnsafePaths() {
        ValidatedValue<?> normalized = assertInstanceOf(
            ValidatedValue.class,
            unwrapOkObj(validateDocPath$Fn.invoke(UntrustedValue.of("  ./docs\\specs\\guide.md  ")))
        );
        assertEquals("docs/specs/guide.md", normalized.value());

        for (String invalid : List.of("", "   ", "../x.md", "/docs/x.md", "docs/../x.md", "docs/.md", "README.md", "docs/a.txt", "docs/a\u0000.md")) {
            ValidationError err = assertInstanceOf(
                ValidationError.class,
                unwrapErrObj(validateDocPath$Fn.invoke(UntrustedValue.of(invalid)))
            );
            assertFalse(err.code().isBlank());
            assertFalse(err.message().isBlank());
        }

        ValidationError nulContent = assertInstanceOf(
            ValidationError.class,
            unwrapErrObj(validateDocContent$Fn.invoke(UntrustedValue.of("ok\u0000bad")))
        );
        assertEquals("E_DOC_CONTENT_NUL", nulContent.code());
    }

    @Test
    void selectionContextEmptySelectionFallsBackToViewBlockAndAllActionableViolations(@TempDir Path repoRoot) throws Exception {
        String dslRel = "docs/architecture/workspace.dsl";
        String jsonRel = "docs/architecture/workspace.json";
        String dsl = """
            workspace "Mini" "Mini workspace" {
                !identifiers hierarchical
                model {
                    user = person "User"
                    app = softwareSystem "Mini App" {
                        web = container "Web UI" "Browser UI" "React"
                        api = container "API" "Backend API" "Java 25"
                        bare = container "Bare Service"
                        web -> api "Calls" "JSON"
                        api -> bare "Forwards" "JSON"
                    }
                    user -> app.web "Uses" "HTTPS"
                }
                views {
                    container app "MiniContainers" "Mini Containers" {
                        include *
                        autoLayout lr
                    }
                }
            }
            """;

        Path dslPath = repoRoot.resolve(dslRel);
        Files.createDirectories(dslPath.getParent());
        Files.writeString(dslPath, dsl, StandardCharsets.UTF_8);

        unwrapOkStr(saveUntrustedDoc$Fn.invoke(
            repoRoot.toString(),
            UntrustedValue.of("docs/specs/overview.md"),
            UntrustedValue.of("# Mini Overview\n\n:::c4-view{key=\"MiniContainers\"}\n")
        ));

        String reqJson = MAPPER.writeValueAsString(Map.of(
            "viewKey", "MiniContainers",
            "nodeIds", List.of(),
            "edgeIds", List.of()
        ));
        JsonNode ctx = MAPPER.readTree(unwrapOkStr(getSelectionContext$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, dslPath.toString(), reqJson, Optional.empty()
        )));
        assertEquals("MiniContainers", ctx.path("viewKey").asText());
        assertEquals(0, ctx.path("selectedNodes").size());
        assertTrue(ctx.path("dslExcerpts").size() >= 1);
        assertTrue(ctx.path("dslExcerpts").get(0).path("content").asText().contains("MiniContainers"));
        assertTrue(ctx.path("linkedDocs").size() >= 1);
        assertTrue(ctx.path("violations").size() > 0);
        assertTrue(ctx.path("promptSummary").asText().contains("MiniContainers"));

        // Verify multi-node deduplication & targeted violation surfacing for Bare Service
        JsonNode loaded = MAPPER.readTree(unwrapOkStr(loadWorkspace$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, dslPath.toString(), Optional.of("MiniContainers")
        )));
        JsonNode nodes = loaded.path("state").path("activeGraph").path("nodes");
        String webId = findNodeId(nodes, "Web UI");
        String bareId = findNodeId(nodes, "Bare Service");

        String dupReqJson = MAPPER.writeValueAsString(Map.of(
            "viewKey", "MiniContainers",
            "nodeIds", List.of(webId, webId, bareId),
            "edgeIds", List.of(),
            "includeAdrContent", true
        ));
        JsonNode multiCtx = MAPPER.readTree(unwrapOkStr(getSelectionContext$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, dslPath.toString(), dupReqJson, Optional.empty()
        )));
        assertEquals(2, multiCtx.path("selectedNodes").size(), "Duplicate nodeIds must be deduplicated");
        assertTrue(multiCtx.path("violations").size() > 0,
            "Selecting Bare Service must surface relevant inspection violations");

        JsonNode valRes = MAPPER.readTree(unwrapOkStr(validateDsl$Fn.invoke(
            repoRoot.toString(), jsonRel, dslPath.toString(), UntrustedValue.of(dsl)
        )));
        assertTrue(valRes.path("valid").asBoolean());
        assertEquals(1, valRes.path("viewCount").asInt());

        JsonNode inspRes = MAPPER.readTree(unwrapOkStr(inspectWorkspace$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, dslPath.toString(), Optional.empty()
        )));
        assertTrue(inspRes.path("valid").asBoolean());

        JsonNode sumRes = MAPPER.readTree(unwrapOkStr(getWorkspaceSummary$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, dslPath.toString()
        )));
        assertEquals("Mini", sumRes.path("workspaceName").asText());

        String updatedDsl = dsl.replace("Browser UI", "Updated Browser UI");
        unwrapOkStr(saveUntrustedDsl$Fn.invoke(
            repoRoot.toString(), dslRel, jsonRel, dslPath.toString(),
            UntrustedValue.of(updatedDsl), Optional.of("MiniContainers")
        ));
        assertEquals(updatedDsl, Files.readString(dslPath, StandardCharsets.UTF_8));
        assertFalse(Files.exists(repoRoot.resolve(jsonRel)), "saveUntrustedDsl must never create or modify workspace.json");
    }

    private static DslDecl findDecl(List<?> decls, String shortId) {
        for (Object item : decls) {
            DslDecl d = assertInstanceOf(DslDecl.class, item);
            if (shortId.equals(d.shortId())) return d;
        }
        fail("Declaration not found: " + shortId);
        return null;
    }

    private static String findNodeId(JsonNode nodes, String name) {
        for (JsonNode n : nodes) {
            if (name.equals(n.path("name").asText())) return n.path("id").asText();
        }
        fail("Node not found: " + name);
        return "";
    }

    private static Object unwrapOkObj(Object res) {
        assertInstanceOf(Map.Entry.class, res);
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Ok", entry.getKey(), "Expected Ok, got Err: " + entry.getValue());
        return entry.getValue();
    }

    private static Object unwrapErrObj(Object res) {
        assertInstanceOf(Map.Entry.class, res);
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        assertEquals("Err", entry.getKey(), "Expected Err, got Ok: " + entry.getValue());
        return entry.getValue();
    }

    private static String unwrapOkStr(Object res) {
        return unwrapOkObj(res).toString();
    }
}
