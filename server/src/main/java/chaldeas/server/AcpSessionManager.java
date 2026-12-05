package chaldeas.server;

import chaldeas.adapters.AcpAgentPreset;
import chaldeas.adapters.AcpClientAdapter;
import chaldeas.adapters.AcpEventListener;
import chaldeas.adapters.ConfinedFileBridge;
import chaldeas.adapters.StagedDiffProposal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Thread-safe manager for active ACP STDIO agent sessions, in-memory staged diff proposals,
 * YAME {@code DiffReviewFlow} approvals/rejections, and deterministic ADR draft generation.
 *
 * <p>Locking discipline: internal session state locks are NEVER held while invoking
 * {@link #wsBroadcaster} callbacks or performing blocking ACP subprocess I/O.
 */
public final class AcpSessionManager implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record SessionStartResult(String sessionId, String presetId, String status) {}

    public record PromptResult(boolean ok, String sessionId, String status, String stopReason) {}

    public record CancelResult(boolean cancelled, String sessionId, String status) {}

    public record DiffResolutionOutcome(boolean found, boolean ok, String jsonOrError, String targetPath) {}

    private final Path repoRoot;
    private final NgjCoreInvoker coreInvoker;
    private final Consumer<String> wsBroadcaster;
    private final Object sessionLock = new Object();
    private final ConcurrentHashMap<String, StagedDiffProposal> stagedDiffs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> targetWriteLocks = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<String> diffOrder = new CopyOnWriteArrayList<>();

    private AcpClientAdapter activeAdapter;
    private String activeSessionId;
    private String activePresetId;
    private boolean closed;

    public AcpSessionManager(Path repoRoot, NgjCoreInvoker coreInvoker, Consumer<String> wsBroadcaster) {
        this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot must not be null").toAbsolutePath().normalize();
        this.coreInvoker = Objects.requireNonNull(coreInvoker, "coreInvoker must not be null");
        this.wsBroadcaster = wsBroadcaster != null ? wsBroadcaster : _ -> {};
    }

    public List<AcpAgentPreset> listAgents() {
        return AcpAgentPreset.builtInPresets();
    }

    public SessionStartResult startSession(String presetId, String customCommand, List<String> customArgs) {
        AcpAgentPreset resolvedPreset = resolvePreset(presetId, customCommand, customArgs);

        AcpClientAdapter previous;
        synchronized (sessionLock) {
            if (closed) {
                throw new IllegalStateException("AcpSessionManager is closed");
            }
            previous = activeAdapter;
            activeAdapter = null;
            activeSessionId = null;
            activePresetId = null;
        }
        if (previous != null) {
            previous.close();
        }

        AcpEventListener listener = createListener();
        AcpClientAdapter started = AcpClientAdapter.connect(repoRoot, resolvedPreset, listener);
        String sid = started.sessionId();

        AcpClientAdapter displaced = null;
        boolean racedClose = false;
        synchronized (sessionLock) {
            if (closed) {
                racedClose = true;
            } else {
                displaced = activeAdapter;
                activeAdapter = started;
                activeSessionId = sid;
                activePresetId = resolvedPreset.id();
            }
        }
        if (racedClose) {
            started.close();
            throw new IllegalStateException("AcpSessionManager is closed");
        }
        if (displaced != null && displaced != started) {
            displaced.close();
        }

        return new SessionStartResult(sid, resolvedPreset.id(), "connected");
    }

    public PromptResult sendPrompt(
        String sessionId,
        String prompt,
        String viewKey,
        List<String> selectedElementIds,
        List<String> selectedEdgeIds
    ) {
        AcpClientAdapter adapter;
        String currentSessionId;
        synchronized (sessionLock) {
            adapter = activeAdapter;
            currentSessionId = activeSessionId;
        }
        if (adapter == null || !adapter.isConnected()) {
            throw new IllegalStateException("No active ACP session");
        }
        String targetSession = (sessionId == null || sessionId.isBlank()) ? currentSessionId : sessionId;
        String enrichedPrompt = enrichPromptWithSelectionContext(
            prompt != null ? prompt : "",
            viewKey,
            selectedElementIds,
            selectedEdgeIds
        );

        String stopReason = adapter.prompt(targetSession, enrichedPrompt);
        return new PromptResult(true, targetSession, "idle", stopReason);
    }

    public CancelResult cancelPrompt(String sessionId) {
        AcpClientAdapter adapter;
        String currentSessionId;
        synchronized (sessionLock) {
            adapter = activeAdapter;
            currentSessionId = activeSessionId;
        }
        String targetSession = (sessionId == null || sessionId.isBlank())
            ? (currentSessionId != null ? currentSessionId : "")
            : sessionId;
        if (adapter != null && adapter.isConnected()) {
            adapter.cancel(targetSession);
            return new CancelResult(true, targetSession, "cancelling");
        }
        return new CancelResult(false, targetSession, "disconnected");
    }

    public List<StagedDiffProposal> listDiffs() {
        List<StagedDiffProposal> out = new ArrayList<>(diffOrder.size());
        for (String id : diffOrder) {
            StagedDiffProposal proposal = stagedDiffs.get(id);
            if (proposal != null) {
                out.add(proposal);
            }
        }
        return out;
    }

    public StagedDiffProposal stageProposal(StagedDiffProposal proposal) {
        Objects.requireNonNull(proposal, "proposal must not be null");
        stagedDiffs.put(proposal.id(), proposal);
        diffOrder.addIfAbsent(proposal.id());
        broadcastDiffProposed(proposal);
        return proposal;
    }

    public DiffResolutionOutcome approveDiff(
        String diffId,
        Optional<String> requestedViewKey,
        Consumer<String> selfWriteMarker
    ) {
        if (diffId == null || diffId.isBlank()) {
            return new DiffResolutionOutcome(false, false, "Diff ID must not be blank", "");
        }
        StagedDiffProposal[] claimed = new StagedDiffProposal[1];
        String[] conflictStatus = new String[1];
        stagedDiffs.compute(diffId, (_, existing) -> {
            if (existing == null) {
                return null;
            }
            if (!"pending".equalsIgnoreCase(existing.status())) {
                conflictStatus[0] = existing.status();
                return existing;
            }
            claimed[0] = existing;
            return existing.withStatus("Resolving");
        });
        if (claimed[0] == null) {
            if (conflictStatus[0] != null) {
                StagedDiffProposal current = stagedDiffs.get(diffId);
                String targetPath = current != null ? current.targetPath() : "";
                return new DiffResolutionOutcome(true, false, "Staged diff already finalized: " + conflictStatus[0], targetPath);
            }
            return new DiffResolutionOutcome(false, false, "Staged diff not found: " + diffId, "");
        }

        StagedDiffProposal proposal = claimed[0];
        String primaryDslPath = coreInvoker.dslRelPath();
        boolean isPrimaryDsl = proposal.targetPath().equals(primaryDslPath);
        boolean isOtherDsl = !isPrimaryDsl
            && ("dsl".equalsIgnoreCase(proposal.targetKind()) || proposal.targetPath().toLowerCase().endsWith(".dsl"));

        if (isOtherDsl) {
            String errMsg = "Refusing to approve non-primary DSL path '" + proposal.targetPath()
                + "'; only primary workspace DSL '" + primaryDslPath + "' may be approved";
            stagedDiffs.put(diffId, proposal.withStatus("Rejected"));
            broadcastDiffResolved(diffId, "Rejected", proposal.targetPath(), errMsg);
            return new DiffResolutionOutcome(true, false, errMsg, proposal.targetPath());
        }

        String targetKey = isPrimaryDsl ? primaryDslPath : proposal.targetPath();
        Object writeLock = targetWriteLocks.computeIfAbsent(targetKey, _ -> new Object());

        NgjCoreInvoker.CoreResult result = null;
        String staleError = null;
        RuntimeException thrown = null;
        synchronized (writeLock) {
            try {
                String diskNow = ConfinedFileBridge.readOptionalFile(repoRoot.toString(), targetKey);
                String actualOriginal = diskNow != null ? diskNow : "";
                String expectedOriginal = proposal.originalContent() != null ? proposal.originalContent() : "";
                if (!actualOriginal.equals(expectedOriginal)) {
                    staleError = "Stale staged diff for '" + proposal.targetPath()
                        + "': target file changed on disk since proposal was staged";
                }
            } catch (IOException | SecurityException ex) {
                staleError = "Failed to verify target file before approval: " + ex.getMessage();
            }

            if (staleError != null) {
                stagedDiffs.put(diffId, proposal.withStatus("Rejected"));
            } else {
                if (selfWriteMarker != null) {
                    selfWriteMarker.accept(targetKey);
                }
                try {
                    result = isPrimaryDsl
                        ? coreInvoker.approveDslDiff(proposal.proposedContent(), requestedViewKey)
                        : coreInvoker.approveDocDiff(proposal.targetPath(), proposal.proposedContent());
                    stagedDiffs.put(diffId, proposal.withStatus(result.ok() ? "Approved" : "Rejected"));
                } catch (RuntimeException ex) {
                    stagedDiffs.put(diffId, proposal.withStatus("Rejected"));
                    thrown = ex;
                }
            }
        }

        if (thrown != null) {
            broadcastDiffResolved(diffId, "Rejected", proposal.targetPath(), thrown.getMessage());
            throw thrown;
        }

        if (staleError != null) {
            broadcastDiffResolved(diffId, "Rejected", proposal.targetPath(), staleError);
            return new DiffResolutionOutcome(true, false, staleError, proposal.targetPath());
        }

        if (result.ok()) {
            broadcastDiffResolved(diffId, "Approved", proposal.targetPath(), null);
            return new DiffResolutionOutcome(true, true, result.value(), proposal.targetPath());
        }

        broadcastDiffResolved(diffId, "Rejected", proposal.targetPath(), result.value());
        return new DiffResolutionOutcome(true, false, result.value(), proposal.targetPath());
    }

    public DiffResolutionOutcome rejectDiff(String diffId, String reason) {
        if (diffId == null || diffId.isBlank()) {
            return new DiffResolutionOutcome(false, false, "Diff ID must not be blank", "");
        }
        StagedDiffProposal[] claimed = new StagedDiffProposal[1];
        String[] conflictStatus = new String[1];
        stagedDiffs.compute(diffId, (_, existing) -> {
            if (existing == null) {
                return null;
            }
            if (!"pending".equalsIgnoreCase(existing.status())) {
                conflictStatus[0] = existing.status();
                return existing;
            }
            claimed[0] = existing;
            return existing.withStatus("Resolving");
        });
        if (claimed[0] == null) {
            if (conflictStatus[0] != null) {
                StagedDiffProposal current = stagedDiffs.get(diffId);
                String targetPath = current != null ? current.targetPath() : "";
                return new DiffResolutionOutcome(true, false, "Staged diff already finalized: " + conflictStatus[0], targetPath);
            }
            return new DiffResolutionOutcome(false, false, "Staged diff not found: " + diffId, "");
        }

        StagedDiffProposal proposal = claimed[0];
        String safeReason = (reason == null || reason.isBlank()) ? "Rejected by reviewer" : reason.trim();
        NgjCoreInvoker.CoreResult result = coreInvoker.rejectDiff(proposal.targetPath(), safeReason);
        stagedDiffs.put(diffId, proposal.withStatus("Rejected"));
        broadcastDiffResolved(diffId, "Rejected", proposal.targetPath(), safeReason);
        return new DiffResolutionOutcome(true, result.ok(), result.value(), proposal.targetPath());
    }

    public NgjCoreInvoker.CoreResult createAdrDraft(
        String title,
        String contextSummary,
        String decisionSummary,
        String consequencesSummary,
        boolean stageAsDiff
    ) {
        NgjCoreInvoker.CoreResult draftResult = coreInvoker.createAdrDraft(
            title,
            contextSummary,
            decisionSummary,
            consequencesSummary
        );
        if (draftResult.ok() && stageAsDiff) {
            stageAdrDraftProposal(draftResult.value());
        }
        return draftResult;
    }

    public String activeSessionId() {
        synchronized (sessionLock) {
            return activeSessionId;
        }
    }

    public String activePresetId() {
        synchronized (sessionLock) {
            return activePresetId;
        }
    }

    @Override
    public void close() {
        AcpClientAdapter toClose;
        synchronized (sessionLock) {
            closed = true;
            toClose = activeAdapter;
            activeAdapter = null;
            activeSessionId = null;
            activePresetId = null;
        }
        if (toClose != null) {
            toClose.close();
        }
    }

    private AcpEventListener createListener() {
        return new AcpEventListener() {
            @Override
            public void onChunk(String sessionId, String kind, String text) {
                ObjectNode envelope = MAPPER.createObjectNode();
                envelope.put("type", "acp_chunk");
                envelope.put("sessionId", sessionId != null ? sessionId : "");
                envelope.put("kind", kind != null ? kind : "agent_message");
                envelope.put("text", text != null ? text : "");
                emitEnvelope(envelope);
            }

            @Override
            public void onStatus(String sessionId, String status, String detail) {
                ObjectNode envelope = MAPPER.createObjectNode();
                envelope.put("type", "acp_status");
                envelope.put("sessionId", sessionId != null ? sessionId : "");
                envelope.put("status", status != null ? status : "update");
                envelope.put("detail", detail != null ? detail : "");
                emitEnvelope(envelope);
            }

            @Override
            public void onDiffProposed(StagedDiffProposal proposal) {
                if (proposal != null) {
                    stageProposal(proposal);
                }
            }

            @Override
            public void onError(String sessionId, String message) {
                ObjectNode envelope = MAPPER.createObjectNode();
                envelope.put("type", "acp_status");
                envelope.put("sessionId", sessionId != null ? sessionId : "");
                envelope.put("status", "error");
                envelope.put("detail", message != null ? message : "Unknown ACP error");
                emitEnvelope(envelope);
            }
        };
    }

    private void broadcastDiffProposed(StagedDiffProposal proposal) {
        ObjectNode envelope = MAPPER.createObjectNode();
        envelope.put("type", "diff_proposed");
        envelope.set("proposal", MAPPER.valueToTree(proposal));
        emitEnvelope(envelope);
    }

    private void broadcastDiffResolved(String diffId, String status, String targetPath, String reason) {
        ObjectNode envelope = MAPPER.createObjectNode();
        envelope.put("type", "diff_resolved");
        envelope.put("id", diffId);
        envelope.put("status", status);
        if (targetPath != null && !targetPath.isBlank()) {
            envelope.put("targetPath", targetPath);
        }
        if (reason != null && !reason.isBlank()) {
            envelope.put("reason", reason);
        }
        emitEnvelope(envelope);
    }

    private void emitEnvelope(ObjectNode envelope) {
        try {
            String json = MAPPER.writeValueAsString(envelope);
            wsBroadcaster.accept(json);
        } catch (Exception ignored) {
            // Best-effort WS broadcast
        }
    }

    private void stageAdrDraftProposal(String draftJson) {
        try {
            JsonNode draft = MAPPER.readTree(draftJson);
            String path = draft.path("path").asText("");
            String content = draft.path("content").asText("");
            if (path.isBlank() || content.isBlank()) {
                return;
            }
            NgjCoreInvoker.CoreResult previewRes = coreInvoker.previewDiff(path, "", content);
            String unifiedDiff = "";
            int added = 0;
            int removed = 0;
            if (previewRes.ok()) {
                JsonNode summary = MAPPER.readTree(previewRes.value());
                unifiedDiff = summary.path("unifiedDiff").asText("");
                added = summary.path("addedLines").asInt(0);
                removed = summary.path("removedLines").asInt(0);
            }
            StagedDiffProposal proposal = new StagedDiffProposal(
                "diff-" + UUID.randomUUID().toString().substring(0, 8),
                path,
                "doc",
                "",
                content,
                unifiedDiff,
                added,
                removed,
                "pending"
            );
            stageProposal(proposal);
        } catch (Exception ignored) {
            // Draft creation already succeeded; staging is best-effort
        }
    }

    private String enrichPromptWithSelectionContext(
        String rawPrompt,
        String viewKey,
        List<String> selectedElementIds,
        List<String> selectedEdgeIds
    ) {
        boolean hasNodes = selectedElementIds != null && !selectedElementIds.isEmpty();
        boolean hasEdges = selectedEdgeIds != null && !selectedEdgeIds.isEmpty();
        if (!hasNodes && !hasEdges) {
            return rawPrompt;
        }
        try {
            ObjectNode req = MAPPER.createObjectNode();
            req.put("viewKey", viewKey != null ? viewKey : "");
            ArrayNode nodesArr = req.putArray("nodeIds");
            if (hasNodes) {
                for (String id : selectedElementIds) {
                    if (id != null && !id.isBlank()) {
                        nodesArr.add(id);
                    }
                }
            }
            ArrayNode edgesArr = req.putArray("edgeIds");
            if (hasEdges) {
                for (String id : selectedEdgeIds) {
                    if (id != null && !id.isBlank()) {
                        edgesArr.add(id);
                    }
                }
            }
            req.put("includeAdrContent", false);
            NgjCoreInvoker.CoreResult ctxRes = coreInvoker.getSelectionContext(
                MAPPER.writeValueAsString(req),
                Optional.empty()
            );
            if (ctxRes.ok()) {
                JsonNode ctxNode = MAPPER.readTree(ctxRes.value());
                String summary = ctxNode.path("promptSummary").asText("");
                if (!summary.isBlank()) {
                    return "[Architecture Selection Context]\n" + summary + "\n\n[User Request]\n" + rawPrompt;
                }
            }
        } catch (Exception ignored) {
            // Fall back to raw prompt if selection context resolution fails
        }
        return rawPrompt;
    }

    private static AcpAgentPreset resolvePreset(String presetId, String customCommand, List<String> customArgs) {
        String cleanId = (presetId == null || presetId.isBlank()) ? "custom" : presetId.trim();
        boolean hasCustomCmd = customCommand != null && !customCommand.isBlank();
        if ("custom".equals(cleanId) || hasCustomCmd) {
            String cmd = hasCustomCmd ? customCommand.trim() : "";
            List<String> args = customArgs == null ? List.of() : List.copyOf(customArgs);
            if (cmd.isBlank()) {
                throw new IllegalArgumentException("ACP agent command must not be blank");
            }
            return new AcpAgentPreset(
                cleanId,
                "custom".equals(cleanId) ? "Custom ACP Agent" : cleanId,
                cmd,
                args,
                "Configured local STDIO ACP agent"
            );
        }
        return AcpAgentPreset.findById(cleanId)
            .orElseThrow(() -> new IllegalArgumentException("Unknown ACP agent preset: " + cleanId));
    }
}
