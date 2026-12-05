package chaldeas.oracle;

import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.saveLayout$Fn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import yame.runtime.UntrustedValue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Clean-room spec-derived oracle test suite for Phase 3b :core YAME DiffReviewFlow,
 * diff approval/rejection APIs, and deterministic ADR draft engine.
 * Covers [AC-1] (CORE-DIFF-PROTOCOL-01) and [AC-2] (CORE-ADR-DRAFT-01).
 */
class Phase3bReviewCoreOracleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DSL_REL = "docs/architecture/workspace.dsl";
    private static final String JSON_REL = "docs/architecture/workspace.json";

    // =========================================================================
    // [AC-1] CORE-DIFF-PROTOCOL-01: DiffReviewFlow protocol, buildDiffSummary,
    //        previewDiff, approveDslDiff, approveDocDiff, rejectDiff
    // =========================================================================

    @Test
    @DisplayName("[AC-1] ReviewEngine declares @must_resolve DiffReviewFlow protocol, @derive(JsonCodec) records, and deterministic buildDiffSummary/previewDiff")
    void ac1_diffReviewFlowProtocolAndDeterministicDiffSummary() throws Exception {
        Path reviewEnginePath = resolveRepoFile("core/src/main/yame/chaldeas/core/review/ReviewEngine.yame");
        String reviewSrc = Files.readString(reviewEnginePath, StandardCharsets.UTF_8);

        assertTrue(reviewSrc.contains("package chaldeas.core.review;"),
            "ReviewEngine.yame must declare package chaldeas.core.review");
        assertTrue(reviewSrc.contains("@must_resolve"),
            "DiffReviewFlow must be annotated with @must_resolve");
        assertTrue(reviewSrc.contains("public protocol DiffReviewFlow"),
            "ReviewEngine.yame must declare public protocol DiffReviewFlow");
        assertTrue(reviewSrc.contains("initial Pending;"),
            "DiffReviewFlow must declare initial Pending");
        assertTrue(reviewSrc.contains("states Validated;"),
            "DiffReviewFlow must declare states Validated");
        assertTrue(reviewSrc.contains("final Approved, Rejected;")
                || (reviewSrc.contains("Approved") && reviewSrc.contains("Rejected") && reviewSrc.contains("final ")),
            "DiffReviewFlow must declare final states Approved, Rejected");
        assertTrue(Pattern.compile("transition\\s+validate\\s*\\(\\s*Pending\\s*\\)\\s*->\\s*Validated\\s+effects\\s*\\(\\s*\\)\\s*;")
                .matcher(reviewSrc).find(),
            "DiffReviewFlow must declare pure validate(Pending) -> Validated transition");
        assertTrue(Pattern.compile("transition\\s+approve\\s*\\(\\s*Validated\\s*\\)\\s*->\\s*Approved\\s+effects\\s*\\(\\s*FsWrite\\s*\\)\\s*;")
                .matcher(reviewSrc).find(),
            "DiffReviewFlow must declare approve(Validated) -> Approved effects(FsWrite) transition");
        assertTrue(Pattern.compile("transition\\s+reject\\s*\\(\\s*Pending\\s*\\)\\s*->\\s*Rejected\\s+effects\\s*\\(\\s*\\)\\s*;")
                .matcher(reviewSrc).find(),
            "DiffReviewFlow must declare pure reject(Pending) -> Rejected transition");
        assertTrue(Pattern.compile("transition\\s+reject\\s*\\(\\s*Validated\\s*\\)\\s*->\\s*Rejected\\s+effects\\s*\\(\\s*\\)\\s*;")
                .matcher(reviewSrc).find(),
            "DiffReviewFlow must declare pure reject(Validated) -> Rejected transition");

        assertFalse(Pattern.compile("\\b(?:java\\.io\\.|java\\.nio\\.file\\.|java\\.net\\.|io\\.javalin\\.)")
                .matcher(reviewSrc).find(),
            "ReviewEngine.yame must never directly import java.io/nio.file/net/javalin");

        // Verify compiled @derive(JsonCodec) model classes exist with toJson/fromJson
        for (String recordName : List.of("DiffSummary", "AdrDraft", "DiffApprovalResult", "DiffRejectionResult")) {
            Class<?> recordClass = loadRequiredClass("chaldeas.core.model." + recordName);
            assertNotNull(recordClass.getMethod("toJson"),
                recordName + " must expose @derive(JsonCodec) toJson()");
            assertNotNull(recordClass.getMethod("fromJson", String.class),
                recordName + " must expose @derive(JsonCodec) fromJson(String)");
        }

        // Verify pure deterministic buildDiffSummary in chaldeas.core.review
        String original = "line1\nline2\nline3\n";
        String modified = "line1\nline2-updated\nline3\nline4-added\n";

        Object noChangeObj = invokeFqcn(
            "chaldeas.core.review.buildDiffSummary$Fn",
            new Class<?>[]{String.class, String.class, String.class},
            "docs/architecture/workspace.dsl", original, original
        );
        JsonNode noChangeSummary = MAPPER.readTree(invokeToJson(noChangeObj));
        assertFalse(noChangeSummary.path("hasChanges").asBoolean(true),
            "Identical content must produce hasChanges=false");
        assertEquals(0, readIntField(noChangeSummary, "addedLines", "addedCount", "added"));
        assertEquals(0, readIntField(noChangeSummary, "removedLines", "removedCount", "removed"));

        Object changedObj1 = invokeFqcn(
            "chaldeas.core.review.buildDiffSummary$Fn",
            new Class<?>[]{String.class, String.class, String.class},
            "docs/architecture/workspace.dsl", original, modified
        );
        Object changedObj2 = invokeFqcn(
            "chaldeas.core.review.buildDiffSummary$Fn",
            new Class<?>[]{String.class, String.class, String.class},
            "docs/architecture/workspace.dsl", original, modified
        );
        String diffJson1 = invokeToJson(changedObj1);
        String diffJson2 = invokeToJson(changedObj2);
        assertEquals(diffJson1, diffJson2, "buildDiffSummary must be deterministic");

        JsonNode diffSummary = MAPPER.readTree(diffJson1);
        assertTrue(diffSummary.path("hasChanges").asBoolean(false),
            "Modified content must produce hasChanges=true");
        assertEquals(2, readIntField(diffSummary, "addedLines", "addedCount", "added"),
            "Expected 2 added lines (line2-updated + line4-added)");
        assertEquals(1, readIntField(diffSummary, "removedLines", "removedCount", "removed"),
            "Expected 1 removed line (line2)");
        String unified = readTextField(diffSummary, "unifiedDiff", "diff", "patch");
        assertTrue(unified.contains("@@"), "Unified diff must contain hunk header @@: " + unified);
        assertTrue(unified.contains("-line2"), "Unified diff must contain removed line: " + unified);
        assertTrue(unified.contains("+line2-updated"), "Unified diff must contain added line: " + unified);
        assertTrue(unified.contains("+line4-added"), "Unified diff must contain appended line: " + unified);

        // Verify WorkspaceService.previewDiff matches buildDiffSummary and is pure
        String previewNoChangeRaw = unwrapOkString(invokeService(
            "previewDiff",
            new Class<?>[]{String.class, String.class, String.class},
            "docs/specs/test.md", original, original
        ));
        JsonNode previewNoChange = MAPPER.readTree(previewNoChangeRaw);
        assertFalse(previewNoChange.path("hasChanges").asBoolean(true));

        String previewChangedRaw = unwrapOkString(invokeService(
            "previewDiff",
            new Class<?>[]{String.class, String.class, String.class},
            "docs/architecture/workspace.dsl", original, modified
        ));
        JsonNode previewChanged = MAPPER.readTree(previewChangedRaw);
        assertTrue(previewChanged.path("hasChanges").asBoolean(false));
        assertEquals(2, readIntField(previewChanged, "addedLines", "addedCount", "added"));
        assertEquals(1, readIntField(previewChanged, "removedLines", "removedCount", "removed"));
    }

    @Test
    @DisplayName("[AC-1] approveDslDiff validates via DiffReviewFlow, writes ONLY workspace.dsl, never mutates workspace.json, and rejectDiff leaves disk untouched")
    void ac1_approveDslDiffAndRejectDiffPreserveLayoutAndDiskOnError(@TempDir Path repoRoot) throws Exception {
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        // Seed manual coordinates in workspace.json to prove strict separation
        JsonNode containersGraph = loadGraph(repoRoot, fixture.repoDsl, "Containers");
        String firstNodeId = containersGraph.path("nodes").get(0).path("id").asText();
        String layoutReq = """
            {
              "viewKey": "Containers",
              "nodes": [ { "id": "%s", "x": 512.0, "y": 333.0 } ],
              "edges": []
            }
            """.formatted(firstNodeId);
        unwrapOkString(saveLayout$Fn.invoke(
            repoRoot.toString(), DSL_REL, JSON_REL, fixture.repoDsl.toString(), layoutReq
        ));

        byte[] initialDslBytes = Files.readAllBytes(fixture.repoDsl);
        byte[] initialJsonBytes = Files.readAllBytes(fixture.repoJson);

        // 1. Invalid / empty DSL must transition to Rejected and NEVER touch disk
        for (String invalidDsl : List.of("", "   \n\t ", "workspace \"Broken\" { model { a = softwareSystem")) {
            Object res = invokeService(
                "approveDslDiff",
                new Class<?>[]{String.class, String.class, String.class, UntrustedValue.class, Optional.class},
                repoRoot.toString(), DSL_REL, JSON_REL,
                UntrustedValue.of(invalidDsl), Optional.of("Containers")
            );
            assertRejectedResult(res, "Invalid DSL must be rejected");
            assertArrayEquals(initialDslBytes, Files.readAllBytes(fixture.repoDsl),
                "Rejected approveDslDiff must leave workspace.dsl untouched");
            assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
                "Rejected approveDslDiff must NEVER mutate workspace.json");
        }

        // 2. rejectDiff must return DiffRejectionResult JSON without touching disk
        String rejectedJson = unwrapOkString(invokeService(
            "rejectDiff",
            new Class<?>[]{String.class, String.class},
            DSL_REL, "Reviewer rejected proposal"
        ));
        JsonNode rejectedNode = MAPPER.readTree(rejectedJson);
        assertTrue(rejectedNode.isObject(), "rejectDiff must return JSON object");
        String rejStatus = rejectedNode.path("status").asText("").toLowerCase();
        if (!rejStatus.isEmpty()) {
            assertTrue(rejStatus.contains("reject"), "Expected rejected status, got: " + rejectedJson);
        }
        assertArrayEquals(initialDslBytes, Files.readAllBytes(fixture.repoDsl),
            "rejectDiff must never touch workspace.dsl");
        assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
            "rejectDiff must never touch workspace.json");

        // 3. Valid modified DSL must update ONLY workspace.dsl and keep workspace.json byte-for-byte identical
        String updatedDsl = fixture.originalDsl.replace("Value records, enums", "Reviewed value records, enums");
        assertNotEquals(fixture.originalDsl, updatedDsl);
        String approvedJson = unwrapOkString(invokeService(
            "approveDslDiff",
            new Class<?>[]{String.class, String.class, String.class, UntrustedValue.class, Optional.class},
            repoRoot.toString(), DSL_REL, JSON_REL,
            UntrustedValue.of(updatedDsl), Optional.of("CoreComponents")
        ));
        JsonNode approvedNode = MAPPER.readTree(approvedJson);
        assertTrue(approvedNode.isObject(), "approveDslDiff must return DiffApprovalResult JSON");
        if (approvedNode.has("approved")) {
            assertTrue(approvedNode.path("approved").asBoolean());
        }
        String appStatus = approvedNode.path("status").asText("").toLowerCase();
        if (!appStatus.isEmpty()) {
            assertTrue(appStatus.contains("approv"), "Expected approved status, got: " + approvedJson);
        }
        assertEquals(updatedDsl, Files.readString(fixture.repoDsl, StandardCharsets.UTF_8),
            "approveDslDiff must write approved DSL to workspace.dsl");
        assertArrayEquals(initialJsonBytes, Files.readAllBytes(fixture.repoJson),
            "approveDslDiff must NEVER mutate workspace.json (byte-for-byte identical)");
    }

    @Test
    @DisplayName("[AC-1] approveDocDiff confines writes strictly to docs/**/*.md and rejects traversal, symlink escape, non-md, blank, and NUL inputs")
    void ac1_approveDocDiffEnforcesPathConfinementAndValidation(@TempDir Path tempParent) throws Exception {
        Path repoRoot = tempParent.resolve("repo");
        Files.createDirectories(repoRoot);
        FixtureRepo fixture = setupDogfoodRepo(repoRoot);

        byte[] dslBytesBefore = Files.readAllBytes(fixture.repoDsl);
        byte[] jsonBytesBefore = Files.readAllBytes(fixture.repoJson);

        Path outsideSecret = tempParent.resolve("outside-secret.md");
        Files.writeString(outsideSecret, "OUTSIDE_SECRET_DO_NOT_TOUCH", StandardCharsets.UTF_8);

        Path symlinkEscape = repoRoot.resolve("docs/specs/symlink-escape.md");
        Files.createSymbolicLink(symlinkEscape, outsideSecret);

        Path readme = repoRoot.resolve("README.md");
        Files.writeString(readme, "ORIGINAL_README_DO_NOT_TOUCH", StandardCharsets.UTF_8);

        for (String[] badCase : new String[][]{
            {"../outside-write.md", "# Escape\n"},
            {outsideSecret.toAbsolutePath().toString(), "# Abs Escape\n"},
            {"/etc/passwd", "# Root Escape\n"},
            {"README.md", "# Hijacked Readme\n"},
            {"docs/not-markdown.txt", "# Wrong extension\n"},
            {"docs/specs/../escape.md", "# Dotdot Escape\n"},
            {"docs/specs/symlink-escape.md", "# Symlink Escape\n"},
            {"   ", "# Blank Path\n"},
            {"docs/specs/nul\u0000.md", "# Nul Path\n"},
            {"docs/specs/blank-content.md", "   \n\t  "},
            {"docs/specs/nul-content.md", "# Nul\nbody\u0000tail"}
        }) {
            Object res = invokeService(
                "approveDocDiff",
                new Class<?>[]{String.class, UntrustedValue.class, UntrustedValue.class},
                repoRoot.toString(), UntrustedValue.of(badCase[0]), UntrustedValue.of(badCase[1])
            );
            assertRejectedResult(res, "Expected rejection for doc path=" + badCase[0]);
        }

        assertFalse(Files.exists(tempParent.resolve("outside-write.md")));
        assertFalse(Files.exists(tempParent.resolve("escape.md")));
        assertFalse(Files.exists(repoRoot.resolve("docs/not-markdown.txt")));
        assertFalse(Files.exists(repoRoot.resolve("docs/specs/blank-content.md")));
        assertFalse(Files.exists(repoRoot.resolve("docs/specs/nul-content.md")));
        assertEquals("OUTSIDE_SECRET_DO_NOT_TOUCH", Files.readString(outsideSecret, StandardCharsets.UTF_8));
        assertEquals("ORIGINAL_README_DO_NOT_TOUCH", Files.readString(readme, StandardCharsets.UTF_8));

        // Valid doc approval
        String docRel = "docs/specs/phase3b-approved-note.md";
        String docContent = "# Approved Spec Note\n\n:::c4-view{key=\"Containers\" theme=\"c4\"}\n";
        String approvedDocJson = unwrapOkString(invokeService(
            "approveDocDiff",
            new Class<?>[]{String.class, UntrustedValue.class, UntrustedValue.class},
            repoRoot.toString(), UntrustedValue.of(docRel), UntrustedValue.of(docContent)
        ));
        JsonNode approvedDoc = MAPPER.readTree(approvedDocJson);
        assertTrue(approvedDoc.isObject());
        if (approvedDoc.has("approved")) {
            assertTrue(approvedDoc.path("approved").asBoolean());
        }
        assertEquals(docContent, Files.readString(repoRoot.resolve(docRel), StandardCharsets.UTF_8),
            "approveDocDiff must persist confined docs/**/*.md content");
        assertArrayEquals(dslBytesBefore, Files.readAllBytes(fixture.repoDsl),
            "approveDocDiff must not mutate workspace.dsl");
        assertArrayEquals(jsonBytesBefore, Files.readAllBytes(fixture.repoJson),
            "approveDocDiff must not mutate workspace.json");
    }

    // =========================================================================
    // [AC-2] CORE-ADR-DRAFT-01: Deterministic ADR Draft Engine
    // =========================================================================

    @Test
    @DisplayName("[AC-2] createAdrDraft computes sequential NNNN-<slug>.md with MADR sections and Status: Proposed without overwriting disk")
    void ac2_deterministicAdrDraftEngineSequentialAndNonDestructive(@TempDir Path tempParent) throws Exception {
        // Case A: Empty docs/adr starts at 0001
        Path emptyRepo = tempParent.resolve("empty-adr-repo");
        Files.createDirectories(emptyRepo.resolve("docs/adr"));
        String firstDraftRaw = unwrapOkString(invokeService(
            "createAdrDraft",
            new Class<?>[]{String.class, UntrustedValue.class, String.class, String.class, String.class},
            emptyRepo.toString(),
            UntrustedValue.of("Adopt Event Bus"),
            "Direct calls couple components.",
            "Introduce an async domain event bus.",
            "Decouples producers and consumers."
        ));
        JsonNode firstDraft = MAPPER.readTree(firstDraftRaw);
        assertEquals("docs/adr/0001-adopt-event-bus.md", firstDraft.path("path").asText());
        assertAdrNumberEquals(1, firstDraft.path("number"));
        assertEquals("Adopt Event Bus", firstDraft.path("title").asText());
        assertEquals("Proposed", firstDraft.path("status").asText());
        String firstContent = firstDraft.path("content").asText();
        assertTrue(firstContent.contains("# 0001. Adopt Event Bus"), "Expected MADR H1 heading: " + firstContent);
        assertTrue(firstContent.contains("## Status\n\nProposed"), "Expected MADR Status section: " + firstContent);
        assertTrue(firstContent.contains("## Context") && firstContent.contains("Direct calls couple components."),
            "Expected Context section");
        assertTrue(firstContent.contains("## Decision") && firstContent.contains("Introduce an async domain event bus."),
            "Expected Decision section");
        assertTrue(firstContent.contains("## Consequences") && firstContent.contains("Decouples producers and consumers."),
            "Expected Consequences section");
        assertFalse(Files.exists(emptyRepo.resolve("docs/adr/0001-adopt-event-bus.md")),
            "createAdrDraft must be pure FsRead and must NOT write ADR file to disk");

        // Case B: Existing ADRs with gap (0001 and 0003) -> next is max + 1 = 0004
        Path repoRoot = tempParent.resolve("existing-adr-repo");
        Files.createDirectories(repoRoot);
        setupDogfoodRepo(repoRoot);
        Path adr1 = repoRoot.resolve("docs/adr/0001-single-jvm-ngj-architecture.md");
        Path adr3 = repoRoot.resolve("docs/adr/0003-legacy-bridge.md");
        String adr1Before = Files.readString(adr1, StandardCharsets.UTF_8);
        String adr3Content = "# 0003. Legacy Bridge\n\n## Status\n\nSuperseded\n";
        Files.writeString(adr3, adr3Content, StandardCharsets.UTF_8);

        String titleWithPunctuation = "  Use JSON-RPC 2.0 / STDIO!!  ";
        String draft4Raw1 = unwrapOkString(invokeService(
            "createAdrDraft",
            new Class<?>[]{String.class, UntrustedValue.class, String.class, String.class, String.class},
            repoRoot.toString(),
            UntrustedValue.of(titleWithPunctuation),
            "Need local agent transport.",
            "Use JSON-RPC 2.0 over STDIO.",
            "Requires strict stdout discipline."
        ));
        String draft4Raw2 = unwrapOkString(invokeService(
            "createAdrDraft",
            new Class<?>[]{String.class, UntrustedValue.class, String.class, String.class, String.class},
            repoRoot.toString(),
            UntrustedValue.of(titleWithPunctuation),
            "Need local agent transport.",
            "Use JSON-RPC 2.0 over STDIO.",
            "Requires strict stdout discipline."
        ));
        assertEquals(draft4Raw1, draft4Raw2, "createAdrDraft must be deterministic across identical inputs");

        JsonNode draft4 = MAPPER.readTree(draft4Raw1);
        String path4 = draft4.path("path").asText();
        assertTrue(path4.matches("^docs/adr/0004-[a-z0-9-]+\\.md$"),
            "Expected sequential 0004 lowercase ASCII kebab-case slug path, got: " + path4);
        assertAdrNumberEquals(4, draft4.path("number"));
        assertEquals("Proposed", draft4.path("status").asText());
        assertTrue(draft4.path("content").asText().contains("## Status\n\nProposed"));

        // Case C: Non-ASCII / punctuation-only title falls back to architecture-decision
        String fallbackRaw = unwrapOkString(invokeService(
            "createAdrDraft",
            new Class<?>[]{String.class, UntrustedValue.class, String.class, String.class, String.class},
            repoRoot.toString(),
            UntrustedValue.of("!!! --- 日本語"),
            "Ctx", "Dec", "Cons"
        ));
        JsonNode fallbackDraft = MAPPER.readTree(fallbackRaw);
        assertEquals("docs/adr/0004-architecture-decision.md", fallbackDraft.path("path").asText(),
            "Non-ASCII/punctuation-only title must fallback to architecture-decision slug");

        // Ensure existing ADRs were never overwritten
        assertEquals(adr1Before, Files.readString(adr1, StandardCharsets.UTF_8));
        assertEquals(adr3Content, Files.readString(adr3, StandardCharsets.UTF_8));
        assertFalse(Files.exists(repoRoot.resolve(path4)));

        // Case D: Persisting via approveDocDiff writes 0004, then next createAdrDraft yields 0005
        unwrapOkString(invokeService(
            "approveDocDiff",
            new Class<?>[]{String.class, UntrustedValue.class, UntrustedValue.class},
            repoRoot.toString(),
            UntrustedValue.of(path4),
            UntrustedValue.of(draft4.path("content").asText())
        ));
        assertTrue(Files.exists(repoRoot.resolve(path4)));

        String draft5Raw = unwrapOkString(invokeService(
            "createAdrDraft",
            new Class<?>[]{String.class, UntrustedValue.class, String.class, String.class, String.class},
            repoRoot.toString(),
            UntrustedValue.of("Next Sequential Decision"),
            "Ctx5", "Dec5", "Cons5"
        ));
        JsonNode draft5 = MAPPER.readTree(draft5Raw);
        assertEquals("docs/adr/0005-next-sequential-decision.md", draft5.path("path").asText());
        assertAdrNumberEquals(5, draft5.path("number"));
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
        fail("Unable to locate repository file: " + rel);
        return direct;
    }

    private static JsonNode loadGraph(Path repoRoot, Path repoDsl, String viewKey) throws Exception {
        String loadedRaw = unwrapOkString(loadWorkspace$Fn.invoke(
            repoRoot.toString(), DSL_REL, JSON_REL, repoDsl.toString(), Optional.of(viewKey)
        ));
        return MAPPER.readTree(loadedRaw).path("state").path("activeGraph");
    }

    private static Class<?> loadRequiredClass(String fqcn) {
        try {
            return Class.forName(fqcn);
        } catch (ClassNotFoundException e) {
            return fail("Expected YAME compiled class " + fqcn + " to exist", e);
        }
    }

    private static Object invokeService(String fnName, Class<?>[] paramTypes, Object... args) {
        return invokeFqcn("chaldeas.core.service." + fnName + "$Fn", paramTypes, args);
    }

    private static Object invokeFqcn(String fqcn, Class<?>[] paramTypes, Object... args) {
        Class<?> fnClass = loadRequiredClass(fqcn);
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

    private static String invokeToJson(Object target) throws Exception {
        assertNotNull(target, "Record instance must not be null");
        Method toJson = target.getClass().getMethod("toJson");
        Object res = toJson.invoke(target);
        assertInstanceOf(String.class, res, "toJson() must return String");
        return (String) res;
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

    private static String unwrapOkString(Object res) {
        Object val = unwrapOkObject(res);
        assertNotNull(val, "Ok value must not be null");
        return val.toString();
    }

    private static void assertRejectedResult(Object res, String message) throws Exception {
        assertInstanceOf(Map.Entry.class, res, "Result must be Map.Entry");
        Map.Entry<?, ?> entry = (Map.Entry<?, ?>) res;
        if ("Err".equals(entry.getKey())) {
            assertFalse(String.valueOf(entry.getValue()).isBlank(), message + " (blank Err)");
            return;
        }
        assertEquals("Ok", entry.getKey(), message);
        String jsonStr = String.valueOf(entry.getValue());
        JsonNode node = MAPPER.readTree(jsonStr);
        boolean explicitlyRejected = (node.has("approved") && !node.path("approved").asBoolean(true))
            || node.path("status").asText("").toLowerCase().contains("reject");
        assertTrue(explicitlyRejected, message + "; unexpected Ok payload: " + jsonStr);
    }

    private static int readIntField(JsonNode node, String... names) {
        for (String name : names) {
            if (node.has(name) && node.get(name).isNumber()) {
                return node.get(name).asInt();
            }
        }
        return fail("Expected numeric field among " + List.of(names) + " in " + node);
    }

    private static String readTextField(JsonNode node, String... names) {
        for (String name : names) {
            if (node.has(name) && node.get(name).isTextual()) {
                return node.get(name).asText();
            }
        }
        return fail("Expected string field among " + List.of(names) + " in " + node);
    }

    private static void assertAdrNumberEquals(int expected, JsonNode numberNode) {
        String padded = String.format("%04d", expected);
        if (numberNode.isTextual()) {
            assertTrue(padded.equals(numberNode.asText()) || String.valueOf(expected).equals(numberNode.asText()),
                "Expected ADR number " + padded + ", got: " + numberNode);
        } else if (numberNode.isNumber()) {
            assertEquals(expected, numberNode.asInt(), "Expected ADR number " + expected);
        } else {
            fail("Expected ADR number field to be string or number, got: " + numberNode);
        }
    }
}
