package chaldeas.server;

import chaldeas.adapters.ConfinedFileBridge;
import chaldeas.core.service.approveDocDiff$Fn;
import chaldeas.core.service.approveDslDiff$Fn;
import chaldeas.core.service.createAdrDraft$Fn;
import chaldeas.core.service.getSelectionContext$Fn;
import chaldeas.core.service.getWorkspaceSummary$Fn;
import chaldeas.core.service.inspectWorkspace$Fn;
import chaldeas.core.service.loadDoc$Fn;
import chaldeas.core.service.loadDocsCatalog$Fn;
import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.previewDiff$Fn;
import chaldeas.core.service.previewDsl$Fn;
import chaldeas.core.service.rejectDiff$Fn;
import chaldeas.core.service.resetLayout$Fn;
import chaldeas.core.service.saveLayout$Fn;
import chaldeas.core.service.saveUntrustedDoc$Fn;
import chaldeas.core.service.saveUntrustedDsl$Fn;
import chaldeas.core.service.validateDsl$Fn;
import yame.runtime.UntrustedValue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * Direct compile-time JVM bridge from {@code :server} to compiled NGJ {@code :core} service entrypoints.
 */
public final class NgjCoreInvoker {

    public record CoreResult(boolean ok, String value) {
        public static CoreResult fromNgjResult(Object raw) {
            if (raw instanceof Map.Entry<?, ?> entry) {
                boolean isOk = "Ok".equals(entry.getKey());
                Object val = entry.getValue();
                return new CoreResult(isOk, val != null ? val.toString() : "");
            }
            return new CoreResult(false, "Unexpected NGJ Result representation: " + raw);
        }
    }

    private final String repoRoot;
    private final String dslRelPath;
    private final String jsonRelPath;
    private final String dslAbsPath;

    public NgjCoreInvoker(Path repoRoot, String dslRelPath, String jsonRelPath) {
        Path normalizedRoot = repoRoot.toAbsolutePath().normalize();
        this.repoRoot = normalizedRoot.toString();
        this.dslRelPath = dslRelPath;
        this.jsonRelPath = jsonRelPath;
        try {
            Path resolvedDsl = ConfinedFileBridge.resolveConfined(this.repoRoot, this.dslRelPath);
            ConfinedFileBridge.resolveConfined(this.repoRoot, this.jsonRelPath);
            this.dslAbsPath = resolvedDsl.toString();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to resolve confined workspace paths", e);
        }
    }

    public CoreResult loadWorkspace(Optional<String> requestedViewKey) {
        Object res = loadWorkspace$Fn.invoke(repoRoot, dslRelPath, jsonRelPath, dslAbsPath, normalizeOpt(requestedViewKey));
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult previewDsl(String dslContent, Optional<String> requestedViewKey) {
        Object res = previewDsl$Fn.invoke(
            repoRoot,
            jsonRelPath,
            dslAbsPath,
            dslContent != null ? dslContent : "",
            normalizeOpt(requestedViewKey)
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult saveDslAndPreview(String dslContent, Optional<String> requestedViewKey) {
        Object res = saveUntrustedDsl$Fn.invoke(
            repoRoot,
            dslRelPath,
            jsonRelPath,
            dslAbsPath,
            UntrustedValue.of(dslContent != null ? dslContent : ""),
            normalizeOpt(requestedViewKey)
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult saveLayout(String layoutUpdateJson) {
        Object res = saveLayout$Fn.invoke(repoRoot, dslRelPath, jsonRelPath, dslAbsPath, layoutUpdateJson);
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult resetLayout(String viewKey) {
        Object res = resetLayout$Fn.invoke(repoRoot, dslRelPath, jsonRelPath, dslAbsPath, viewKey);
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult loadDocsCatalog() {
        Object res = loadDocsCatalog$Fn.invoke(repoRoot);
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult loadDoc(String docRelPath) {
        Object res = loadDoc$Fn.invoke(repoRoot, docRelPath != null ? docRelPath : "");
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult saveDoc(String docRelPath, String content) {
        Object res = saveUntrustedDoc$Fn.invoke(
            repoRoot,
            UntrustedValue.of(docRelPath != null ? docRelPath : ""),
            UntrustedValue.of(content != null ? content : "")
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult validateDsl(String dsl) {
        Object res = validateDsl$Fn.invoke(
            repoRoot,
            jsonRelPath,
            dslAbsPath,
            UntrustedValue.of(dsl != null ? dsl : "")
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult inspectWorkspace(Optional<String> candidateDsl) {
        Optional<UntrustedValue<String>> untrusted = candidateDsl == null
            ? Optional.empty()
            : candidateDsl.map(UntrustedValue::of);
        Object res = inspectWorkspace$Fn.invoke(repoRoot, dslRelPath, jsonRelPath, dslAbsPath, untrusted);
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult getWorkspaceSummary() {
        Object res = getWorkspaceSummary$Fn.invoke(repoRoot, dslRelPath, jsonRelPath, dslAbsPath);
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult getSelectionContext(String requestJson, Optional<String> candidateDsl) {
        Optional<UntrustedValue<String>> untrusted = candidateDsl == null
            ? Optional.empty()
            : candidateDsl.map(UntrustedValue::of);
        Object res = getSelectionContext$Fn.invoke(
            repoRoot,
            dslRelPath,
            jsonRelPath,
            dslAbsPath,
            requestJson != null ? requestJson : "{}",
            untrusted
        );
        return CoreResult.fromNgjResult(res);
    }

    public String dslRelPath() {
        return dslRelPath;
    }

    public CoreResult previewDiff(String targetPath, String originalContent, String proposedContent) {
        Object res = previewDiff$Fn.invoke(
            targetPath != null ? targetPath : "",
            originalContent != null ? originalContent : "",
            proposedContent != null ? proposedContent : ""
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult approveDslDiff(String proposedDsl, Optional<String> requestedViewKey) {
        Object res = approveDslDiff$Fn.invoke(
            repoRoot,
            dslRelPath,
            jsonRelPath,
            UntrustedValue.of(proposedDsl != null ? proposedDsl : ""),
            normalizeOpt(requestedViewKey)
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult approveDocDiff(String docRelPath, String proposedContent) {
        Object res = approveDocDiff$Fn.invoke(
            repoRoot,
            UntrustedValue.of(docRelPath != null ? docRelPath : ""),
            UntrustedValue.of(proposedContent != null ? proposedContent : "")
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult rejectDiff(String targetPath, String reason) {
        Object res = rejectDiff$Fn.invoke(
            targetPath != null ? targetPath : "",
            reason != null ? reason : ""
        );
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult createAdrDraft(
        String title,
        String contextSummary,
        String decisionSummary,
        String consequencesSummary
    ) {
        Object res = createAdrDraft$Fn.invoke(
            repoRoot,
            UntrustedValue.of(title != null ? title : ""),
            contextSummary != null ? contextSummary : "",
            decisionSummary != null ? decisionSummary : "",
            consequencesSummary != null ? consequencesSummary : ""
        );
        return CoreResult.fromNgjResult(res);
    }

    private static Optional<String> normalizeOpt(Optional<String> opt) {
        if (opt == null || opt.isEmpty() || opt.get().isBlank()) {
            return Optional.empty();
        }
        return opt;
    }
}
