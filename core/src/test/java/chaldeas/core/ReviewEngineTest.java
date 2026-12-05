package chaldeas.core;

import chaldeas.core.model.AdrDraft;
import chaldeas.core.model.DiffSummary;
import chaldeas.core.model.RawDocFile;
import chaldeas.core.model.RawDocsSnapshot;
import chaldeas.core.review.buildAdrDraft$Fn;
import chaldeas.core.review.buildDiffSummary$Fn;
import chaldeas.core.review.formatAdrNumber$Fn;
import chaldeas.core.review.nextAdrNumber$Fn;
import chaldeas.core.review.slugifyTitle$Fn;
import chaldeas.core.service.approveDocDiff$Fn;
import chaldeas.core.service.createAdrDraft$Fn;
import chaldeas.core.service.previewDiff$Fn;
import chaldeas.core.service.rejectDiff$Fn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import yame.runtime.UntrustedValue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReviewEngineTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void buildDiffSummaryHandlesIdenticalEmptyAndMultiLineEdits() {
        DiffSummary same = buildDiffSummary$Fn.invoke("docs/a.md", "alpha\nbeta\n", "alpha\nbeta\n");
        assertFalse(same.hasChanges());
        assertEquals(0, same.addedLines());
        assertEquals(0, same.removedLines());
        assertEquals("", same.unifiedDiff());

        DiffSummary addedNew = buildDiffSummary$Fn.invoke("docs/new.md", "", "# Title\nBody\n");
        assertTrue(addedNew.hasChanges());
        assertEquals(2, addedNew.addedLines());
        assertEquals(0, addedNew.removedLines());
        assertTrue(addedNew.unifiedDiff().contains("+# Title"));
        assertTrue(addedNew.unifiedDiff().contains("+Body"));

        DiffSummary deletedAll = buildDiffSummary$Fn.invoke("docs/old.md", "one\ntwo\n", "");
        assertTrue(deletedAll.hasChanges());
        assertEquals(0, deletedAll.addedLines());
        assertEquals(2, deletedAll.removedLines());
        assertTrue(deletedAll.unifiedDiff().contains("-one"));
        assertTrue(deletedAll.unifiedDiff().contains("-two"));
    }

    @Test
    void buildDiffSummaryHandlesLargeFileFallbackDeterministically() {
        StringBuilder orig = new StringBuilder();
        StringBuilder prop = new StringBuilder();
        for (int i = 1; i <= 80; i++) {
            orig.append("line-").append(i).append("\n");
            if (i == 5) {
                prop.append("line-5-modified\n");
            } else if (i == 75) {
                prop.append("line-75\n");
                prop.append("line-75-extra\n");
            } else {
                prop.append("line-").append(i).append("\n");
            }
        }
        DiffSummary first = buildDiffSummary$Fn.invoke("docs/large.md", orig.toString(), prop.toString());
        DiffSummary second = buildDiffSummary$Fn.invoke("docs/large.md", orig.toString(), prop.toString());
        assertEquals(first.toJson(), second.toJson());
        assertTrue(first.hasChanges());
        assertEquals(2, first.addedLines());
        assertEquals(1, first.removedLines());
        assertTrue(first.unifiedDiff().contains("-line-5"));
        assertTrue(first.unifiedDiff().contains("+line-5-modified"));
        assertTrue(first.unifiedDiff().contains("+line-75-extra"));
    }

    @Test
    void adrHelpersFormatNumberSlugifyAndBuildMadrDraft() {
        assertEquals("0001", formatAdrNumber$Fn.invoke(1));
        assertEquals("0042", formatAdrNumber$Fn.invoke(42));
        assertEquals("1024", formatAdrNumber$Fn.invoke(1024));
        assertEquals("0001", formatAdrNumber$Fn.invoke(0));

        assertEquals("adopt-event-bus", slugifyTitle$Fn.invoke("Adopt Event Bus"));
        assertEquals("use-acp-0-83-0-sdk", slugifyTitle$Fn.invoke("  Use ACP 0.83.0 SDK!!  "));
        assertEquals("architecture-decision", slugifyTitle$Fn.invoke("--- !!! 日本語 ---"));

        RawDocsSnapshot snapshot = new RawDocsSnapshot(List.of(
            new RawDocFile("docs/adr/0001-init.md", "# 0001. Init\n", 1L),
            new RawDocFile("docs/adr/0007-gap.md", "# 0007. Gap\n", 2L),
            new RawDocFile("docs/specs/01-overview.md", "# Overview\n", 3L),
            new RawDocFile("docs/adr/README.md", "# Index\n", 4L)
        ));
        assertEquals(8, nextAdrNumber$Fn.invoke(snapshot));

        AdrDraft draft = buildAdrDraft$Fn.invoke(8, "  Separate Layout From Model  ", "", "", "");
        assertEquals("docs/adr/0008-separate-layout-from-model.md", draft.path());
        assertEquals("0008", draft.number());
        assertEquals("Separate Layout From Model", draft.title());
        assertEquals("Proposed", draft.status());
        assertTrue(draft.content().contains("# 0008. Separate Layout From Model"));
        assertTrue(draft.content().contains("## Status\n\nProposed"));
        assertTrue(draft.content().contains("## Context"));
        assertTrue(draft.content().contains("## Decision"));
        assertTrue(draft.content().contains("## Consequences"));
    }

    @Test
    void previewRejectAndCreateAdrDraftValidateInputs(@TempDir Path repoRoot) throws Exception {
        Files.createDirectories(repoRoot.resolve("docs/adr"));

        Map.Entry<?, ?> previewRes = previewDiff$Fn.invoke("docs/specs/note.md", "a\n", "a\nb\n");
        assertEquals("Ok", previewRes.getKey());
        JsonNode previewNode = MAPPER.readTree(previewRes.getValue().toString());
        assertTrue(previewNode.path("hasChanges").asBoolean());
        assertEquals(1, previewNode.path("addedLines").asInt());

        Map.Entry<?, ?> rejectRes = rejectDiff$Fn.invoke("docs/specs/note.md", "   ");
        assertEquals("Ok", rejectRes.getKey());
        JsonNode rejectNode = MAPPER.readTree(rejectRes.getValue().toString());
        assertFalse(rejectNode.path("approved").asBoolean());
        assertEquals("Rejected", rejectNode.path("status").asText());
        assertEquals("Rejected by reviewer", rejectNode.path("reason").asText());

        Map.Entry<?, ?> blankTitle = createAdrDraft$Fn.invoke(
            repoRoot.toString(), UntrustedValue.of("   "), "ctx", "dec", "cons"
        );
        assertEquals("Err", blankTitle.getKey());

        Map.Entry<?, ?> nulTitle = createAdrDraft$Fn.invoke(
            repoRoot.toString(), UntrustedValue.of("Bad\u0000Title"), "ctx", "dec", "cons"
        );
        assertEquals("Err", nulTitle.getKey());

        Map.Entry<?, ?> okDraft = createAdrDraft$Fn.invoke(
            repoRoot.toString(), UntrustedValue.of("Introduce Review Protocol"), "Need safety", "Use DiffReviewFlow", "Linear guarantees"
        );
        assertEquals("Ok", okDraft.getKey());
        JsonNode draftNode = MAPPER.readTree(okDraft.getValue().toString());
        String draftPath = draftNode.path("path").asText();
        assertEquals("docs/adr/0001-introduce-review-protocol.md", draftPath);
        assertFalse(Files.exists(repoRoot.resolve(draftPath)));

        Map.Entry<?, ?> approved = approveDocDiff$Fn.invoke(
            repoRoot.toString(),
            UntrustedValue.of(draftPath),
            UntrustedValue.of(draftNode.path("content").asText())
        );
        assertEquals("Ok", approved.getKey());
        assertTrue(Files.exists(repoRoot.resolve(draftPath)));
        assertEquals(draftNode.path("content").asText(), Files.readString(repoRoot.resolve(draftPath), StandardCharsets.UTF_8));
    }
}
