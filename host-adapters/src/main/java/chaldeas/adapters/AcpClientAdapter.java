package chaldeas.adapters;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.AgentParameters;
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport;
import com.agentclientprotocol.sdk.error.AcpException;
import com.agentclientprotocol.sdk.json.JacksonAcpJsonMapper;
import com.agentclientprotocol.sdk.spec.AcpSchema;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Confined STDIO ACP client adapter backed by the official ACP Java SDK.
 *
 * <p>Security invariants:
 * <ul>
 *   <li>Advertises {@code terminal = false} in {@link AcpSchema.ClientCapabilities}.</li>
 *   <li>Confines all {@code fs/read_text_file} requests through {@link ConfinedFileBridge#resolveConfined(String, String)}.</li>
 *   <li>Intercepts all {@code fs/write_text_file} requests into in-memory {@link StagedDiffProposal}s without touching disk.</li>
 * </ul>
 */
public final class AcpClientAdapter implements AutoCloseable {

    private final Path repoRoot;
    private final Path realRepoRoot;
    private final AcpAgentPreset preset;
    private final AcpEventListener listener;
    private final StdioAcpClientTransport transport;
    private final AcpSyncClient client;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile String activeSessionId;

    private AcpClientAdapter(Path repoRoot, AcpAgentPreset preset, AcpEventListener listener) {
        this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot must not be null").toAbsolutePath().normalize();
        this.realRepoRoot = resolveRealRoot(this.repoRoot);
        this.preset = Objects.requireNonNull(preset, "preset must not be null");
        this.listener = Objects.requireNonNull(listener, "listener must not be null");

        if (preset.command().isBlank()) {
            throw new IllegalArgumentException("ACP agent command must not be blank");
        }

        AgentParameters params = AgentParameters.builder(preset.command())
            .args(preset.args())
            .build();
        JacksonAcpJsonMapper jsonMapper = new JacksonAcpJsonMapper(JacksonAcpJsonMapper.defaultObjectMapper());
        this.transport = new StdioAcpClientTransport(params, jsonMapper);
        this.transport.setExceptionHandler(err -> {
            if (!closed.get() && err != null) {
                notifyError(activeSessionId, err.getMessage() == null ? err.toString() : err.getMessage());
            }
        });

        AcpSchema.ClientCapabilities capabilities = AcpSchema.ClientCapabilities.builder()
            .fs(new AcpSchema.FileSystemCapability(true, true))
            .terminal(false)
            .build();

        this.client = AcpClient.sync(this.transport)
            .requestTimeout(Duration.ofSeconds(30))
            .promptTimeout(Duration.ofMinutes(5))
            .clientInfo(new AcpSchema.Implementation("chaldeas", "0.3.0", "Chaldeas Architecture Studio"))
            .clientCapabilities(capabilities)
            .readTextFileHandler(this::handleReadTextFile)
            .writeTextFileHandler(this::handleWriteTextFile)
            .sessionUpdateHandler(this::handleSessionUpdate)
            .build();
    }

    /**
     * Spawns the configured ACP agent subprocess, performs the ACP {@code initialize} handshake,
     * and opens a new session rooted at {@code repoRoot}.
     */
    public static AcpClientAdapter connect(Path repoRoot, AcpAgentPreset preset, AcpEventListener listener) {
        AcpClientAdapter adapter = new AcpClientAdapter(repoRoot, preset, listener);
        try {
            adapter.initializeAndStartSession();
            return adapter;
        } catch (RuntimeException e) {
            adapter.close();
            throw e;
        }
    }

    private void initializeAndStartSession() {
        notifyStatus("", "connecting", preset.label());
        client.initialize();
        AcpSchema.NewSessionResponse sessionResp = client.newSession(
            new AcpSchema.NewSessionRequest(realRepoRoot.toString())
        );
        this.activeSessionId = sessionResp.sessionId();
        notifyStatus(activeSessionId, "connected", preset.label());
    }

    public String sessionId() {
        return activeSessionId;
    }

    public String newSession() {
        ensureOpen();
        AcpSchema.NewSessionResponse sessionResp = client.newSession(
            new AcpSchema.NewSessionRequest(realRepoRoot.toString())
        );
        this.activeSessionId = sessionResp.sessionId();
        notifyStatus(activeSessionId, "connected", preset.label());
        return activeSessionId;
    }

    public boolean isConnected() {
        return !closed.get() && activeSessionId != null && !activeSessionId.isBlank();
    }

    public String prompt(String promptText) {
        return prompt(activeSessionId, promptText);
    }

    public String prompt(String sessionId, String promptText) {
        ensureOpen();
        String targetSession = (sessionId == null || sessionId.isBlank()) ? activeSessionId : sessionId;
        if (targetSession == null || targetSession.isBlank()) {
            throw new IllegalStateException("No active ACP session");
        }
        String safePrompt = promptText == null ? "" : promptText;
        notifyStatus(targetSession, "running", "Prompt started");
        try {
            AcpSchema.PromptResponse resp = client.prompt(AcpSchema.PromptRequest.text(targetSession, safePrompt));
            String stopReason = (resp != null && resp.stopReason() != null)
                ? resp.stopReason().value()
                : "end_turn";
            notifyStatus(targetSession, "idle", stopReason);
            return stopReason;
        } catch (RuntimeException e) {
            notifyError(targetSession, e.getMessage() == null ? e.toString() : e.getMessage());
            notifyStatus(targetSession, "error", "Prompt failed");
            throw e;
        }
    }

    public void cancel() {
        cancel(activeSessionId);
    }

    public void cancel(String sessionId) {
        if (closed.get()) {
            return;
        }
        String targetSession = (sessionId == null || sessionId.isBlank()) ? activeSessionId : sessionId;
        if (targetSession == null || targetSession.isBlank()) {
            return;
        }
        notifyStatus(targetSession, "cancelling", "Cancellation requested");
        client.cancel(new AcpSchema.CancelNotification(targetSession));
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        String sid = activeSessionId == null ? "" : activeSessionId;
        try {
            client.closeGracefully();
        } catch (RuntimeException ignored) {
            try {
                client.close();
            } catch (RuntimeException ignoredAgain) {
                // Best-effort teardown
            }
        } finally {
            notifyStatus(sid, "disconnected", "Session closed");
        }
    }

    private AcpSchema.ReadTextFileResponse handleReadTextFile(AcpSchema.ReadTextFileRequest request) {
        String requestedPath = request == null ? null : request.path();
        if (requestedPath == null || requestedPath.isBlank()) {
            throw new AcpException("Invalid file path");
        }
        try {
            Path resolved = ConfinedFileBridge.resolveConfined(realRepoRoot.toString(), requestedPath);
            if (!Files.exists(resolved) || !Files.isRegularFile(resolved)) {
                throw new AcpException("File not found: " + requestedPath);
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            String sliced = sliceLines(content, request.line(), request.limit());
            return new AcpSchema.ReadTextFileResponse(sliced);
        } catch (SecurityException | IllegalArgumentException e) {
            throw new AcpException("Access denied: path escapes repository confinement");
        } catch (IOException e) {
            throw new AcpException("Failed to read file: " + requestedPath);
        }
    }

    private AcpSchema.WriteTextFileResponse handleWriteTextFile(AcpSchema.WriteTextFileRequest request) {
        String requestedPath = request == null ? null : request.path();
        if (requestedPath == null || requestedPath.isBlank()) {
            throw new AcpException("Invalid file path");
        }
        try {
            Path resolved = ConfinedFileBridge.resolveConfined(realRepoRoot.toString(), requestedPath);
            String relativePath = realRepoRoot.relativize(resolved).toString().replace('\\', '/');
            String targetKind = relativePath.endsWith(".dsl") ? "dsl" : "doc";
            String originalContent = (Files.exists(resolved) && Files.isRegularFile(resolved))
                ? Files.readString(resolved, StandardCharsets.UTF_8)
                : "";
            String proposedContent = request.content() == null ? "" : request.content();

            DiffComputation diff = computeUnifiedDiff(relativePath, originalContent, proposedContent);
            StagedDiffProposal proposal = new StagedDiffProposal(
                "diff-" + UUID.randomUUID().toString().substring(0, 8),
                relativePath,
                targetKind,
                originalContent,
                proposedContent,
                diff.unifiedDiff(),
                diff.addedLines(),
                diff.removedLines(),
                "pending"
            );
            listener.onDiffProposed(proposal);
            return new AcpSchema.WriteTextFileResponse();
        } catch (SecurityException | IllegalArgumentException e) {
            throw new AcpException("Access denied: path escapes repository confinement");
        } catch (IOException e) {
            throw new AcpException("Failed to stage diff for path: " + requestedPath);
        }
    }

    private void handleSessionUpdate(AcpSchema.SessionNotification notification) {
        if (notification == null || notification.update() == null) {
            return;
        }
        String sid = notification.sessionId() == null ? (activeSessionId == null ? "" : activeSessionId) : notification.sessionId();
        AcpSchema.SessionUpdate update = notification.update();
        if (update instanceof AcpSchema.AgentMessageChunk msg) {
            String text = extractText(msg.content());
            if (!text.isEmpty()) {
                listener.onChunk(sid, "agent_message", text);
            }
        } else if (update instanceof AcpSchema.AgentThoughtChunk thought) {
            String text = extractText(thought.content());
            if (!text.isEmpty()) {
                listener.onChunk(sid, "agent_thought", text);
            }
        } else {
            notifyStatus(sid, "update", update.getClass().getSimpleName());
        }
    }

    private static String extractText(AcpSchema.ContentBlock block) {
        if (block instanceof AcpSchema.TextContent textContent && textContent.text() != null) {
            return textContent.text();
        }
        return "";
    }

    private void notifyStatus(String sessionId, String status, String detail) {
        try {
            listener.onStatus(sessionId == null ? "" : sessionId, status, detail == null ? "" : detail);
        } catch (RuntimeException ignored) {
            // Listener failures must not break ACP protocol handling
        }
    }

    private void notifyError(String sessionId, String message) {
        try {
            listener.onError(sessionId == null ? "" : sessionId, message == null ? "Unknown ACP error" : message);
        } catch (RuntimeException ignored) {
            // Listener failures must not break ACP protocol handling
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("AcpClientAdapter is closed");
        }
    }

    private static Path resolveRealRoot(Path root) {
        try {
            return Files.exists(root) ? root.toRealPath() : root;
        } catch (IOException e) {
            return root;
        }
    }

    private static String sliceLines(String content, Integer startLine, Integer limit) {
        if (startLine == null && limit == null) {
            return content;
        }
        String[] lines = content.split("\n", -1);
        int from = startLine == null ? 0 : Math.max(0, startLine - 1);
        if (from >= lines.length) {
            return "";
        }
        int to = limit == null ? lines.length : Math.min(lines.length, from + Math.max(0, limit));
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    private record DiffComputation(String unifiedDiff, int addedLines, int removedLines) {}

    static DiffComputation computeUnifiedDiff(String relativePath, String original, String proposed) {
        List<String> oldLines = splitLines(original);
        List<String> newLines = splitLines(proposed);

        int m = oldLines.size();
        int n = newLines.size();
        int[][] dp = new int[m + 1][n + 1];
        for (int i = m - 1; i >= 0; i--) {
            for (int j = n - 1; j >= 0; j--) {
                if (oldLines.get(i).equals(newLines.get(j))) {
                    dp[i][j] = dp[i + 1][j + 1] + 1;
                } else {
                    dp[i][j] = Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
        }

        List<String> hunkBody = new ArrayList<>();
        int added = 0;
        int removed = 0;
        int i = 0;
        int j = 0;
        while (i < m && j < n) {
            if (oldLines.get(i).equals(newLines.get(j))) {
                hunkBody.add(" " + oldLines.get(i));
                i++;
                j++;
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                hunkBody.add("-" + oldLines.get(i));
                removed++;
                i++;
            } else {
                hunkBody.add("+" + newLines.get(j));
                added++;
                j++;
            }
        }
        while (i < m) {
            hunkBody.add("-" + oldLines.get(i));
            removed++;
            i++;
        }
        while (j < n) {
            hunkBody.add("+" + newLines.get(j));
            added++;
            j++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("--- a/").append(relativePath).append('\n');
        sb.append("+++ b/").append(relativePath).append('\n');
        if (added > 0 || removed > 0) {
            int oldStart = m == 0 ? 0 : 1;
            int newStart = n == 0 ? 0 : 1;
            sb.append("@@ -").append(oldStart).append(',').append(m)
                .append(" +").append(newStart).append(',').append(n).append(" @@\n");
            for (String line : hunkBody) {
                sb.append(line).append('\n');
            }
        }
        return new DiffComputation(sb.toString(), added, removed);
    }

    private static List<String> splitLines(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String normalized = text.replace("\r\n", "\n");
        String[] raw = normalized.split("\n", -1);
        int len = raw.length;
        if (len > 0 && raw[len - 1].isEmpty()) {
            len--;
        }
        List<String> lines = new ArrayList<>(len);
        for (int i = 0; i < len; i++) {
            lines.add(raw[i]);
        }
        return lines;
    }
}
