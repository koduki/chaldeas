package chaldeas.server;

import chaldeas.core.service.loadDoc$Fn;
import chaldeas.core.service.loadDocsCatalog$Fn;
import chaldeas.core.service.loadWorkspace$Fn;
import chaldeas.core.service.previewDsl$Fn;
import chaldeas.core.service.resetLayout$Fn;
import chaldeas.core.service.saveDoc$Fn;
import chaldeas.core.service.saveDslAndPreview$Fn;
import chaldeas.core.service.saveLayout$Fn;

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
        this.dslAbsPath = normalizedRoot.resolve(dslRelPath).normalize().toString();
    }

    public CoreResult loadWorkspace(Optional<String> requestedViewKey) {
        Object res = loadWorkspace$Fn.invoke(repoRoot, dslRelPath, jsonRelPath, dslAbsPath, normalizeOpt(requestedViewKey));
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult previewDsl(String dslContent, Optional<String> requestedViewKey) {
        Object res = previewDsl$Fn.invoke(repoRoot, jsonRelPath, dslAbsPath, dslContent, normalizeOpt(requestedViewKey));
        return CoreResult.fromNgjResult(res);
    }

    public CoreResult saveDslAndPreview(String dslContent, Optional<String> requestedViewKey) {
        Object res = saveDslAndPreview$Fn.invoke(
            repoRoot, dslRelPath, jsonRelPath, dslAbsPath, dslContent, normalizeOpt(requestedViewKey)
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
        Object res = saveDoc$Fn.invoke(repoRoot, docRelPath != null ? docRelPath : "", content != null ? content : "");
        return CoreResult.fromNgjResult(res);
    }

    private static Optional<String> normalizeOpt(Optional<String> opt) {
        if (opt == null || opt.isEmpty() || opt.get().isBlank()) {
            return Optional.empty();
        }
        return opt;
    }
}
