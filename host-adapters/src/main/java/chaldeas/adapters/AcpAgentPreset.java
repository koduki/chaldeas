package chaldeas.adapters;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable descriptor for a local STDIO ACP agent preset.
 */
public record AcpAgentPreset(
    String id,
    String label,
    String command,
    List<String> args,
    String description
) {
    public static final AcpAgentPreset CODEX = new AcpAgentPreset(
        "codex",
        "Codex CLI (ACP)",
        "codex",
        List.of("--acp"),
        "OpenAI Codex CLI over ACP STDIO"
    );

    public static final AcpAgentPreset CLAUDE_CODE = new AcpAgentPreset(
        "claude-code",
        "Claude Code (ACP)",
        "claude",
        List.of("--acp"),
        "Anthropic Claude Code over ACP STDIO"
    );

    public static final AcpAgentPreset GEMINI = new AcpAgentPreset(
        "gemini",
        "Gemini CLI (ACP)",
        "gemini",
        List.of("--experimental-acp"),
        "Google Gemini CLI over ACP STDIO"
    );

    public static final AcpAgentPreset CUSTOM = new AcpAgentPreset(
        "custom",
        "Custom ACP Agent",
        "",
        List.of(),
        "Custom local STDIO ACP agent command"
    );

    private static final List<AcpAgentPreset> BUILT_IN_PRESETS = List.of(
        CODEX,
        CLAUDE_CODE,
        GEMINI,
        CUSTOM
    );

    public AcpAgentPreset {
        Objects.requireNonNull(id, "id must not be null");
        label = label == null ? id : label;
        command = command == null ? "" : command;
        args = args == null ? List.of() : List.copyOf(args);
        description = description == null ? "" : description;
    }

    public static List<AcpAgentPreset> builtInPresets() {
        return BUILT_IN_PRESETS;
    }

    public static Optional<AcpAgentPreset> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        for (AcpAgentPreset preset : BUILT_IN_PRESETS) {
            if (preset.id().equals(id)) {
                return Optional.of(preset);
            }
        }
        return Optional.empty();
    }

    public List<String> fullCommand() {
        if (command.isBlank()) {
            return List.of();
        }
        List<String> cmd = new ArrayList<>(1 + args.size());
        cmd.add(command);
        cmd.addAll(args);
        return List.copyOf(cmd);
    }
}
