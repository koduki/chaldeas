package chaldeas.adapters;

import java.util.List;
import java.util.Optional;

/**
 * Decoupled callback interface invoked by {@link McpServerAdapter} when handling MCP tool calls.
 * Keeps {@code :host-adapters} free of compile-time dependencies on {@code :core} and {@code :server}.
 */
public interface McpToolExecutor {
    record ToolCallOutcome(boolean ok, String payloadOrError) {}

    ToolCallOutcome validateDsl(String dsl);

    ToolCallOutcome inspectWorkspace(Optional<String> candidateDsl);

    ToolCallOutcome getWorkspaceSummary();

    ToolCallOutcome getSelectionContext(
        String viewKey,
        List<String> nodeIds,
        List<String> edgeIds,
        boolean includeAdrContent
    );

    ToolCallOutcome listDocs();

    ToolCallOutcome readDoc(String path);

    ToolCallOutcome saveDsl(String dsl, Optional<String> viewKey);

    ToolCallOutcome saveDoc(String path, String content);
}
