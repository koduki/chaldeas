package chaldeas.adapters;

import java.util.Objects;

/**
 * Immutable in-memory diff proposal staged when an ACP agent invokes {@code fs/write_text_file}.
 * Never written to disk until explicitly approved through the YAME {@code DiffReviewFlow}.
 */
public record StagedDiffProposal(
    String id,
    String targetPath,
    String targetKind,
    String originalContent,
    String proposedContent,
    String unifiedDiff,
    int addedLines,
    int removedLines,
    String status
) {
    public StagedDiffProposal {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(targetPath, "targetPath must not be null");
        targetKind = targetKind == null ? "doc" : targetKind;
        originalContent = originalContent == null ? "" : originalContent;
        proposedContent = proposedContent == null ? "" : proposedContent;
        unifiedDiff = unifiedDiff == null ? "" : unifiedDiff;
        status = (status == null || status.isBlank()) ? "pending" : status;
    }

    public StagedDiffProposal withStatus(String newStatus) {
        return new StagedDiffProposal(
            id,
            targetPath,
            targetKind,
            originalContent,
            proposedContent,
            unifiedDiff,
            addedLines,
            removedLines,
            newStatus
        );
    }
}
