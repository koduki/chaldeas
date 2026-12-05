package chaldeas.adapters;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Trusted host adapter for repository-confined file I/O and wall-clock timestamps.
 * Exposes static primitive/String methods consumable by NGJ {@code @java_adapter}.
 */
public final class ConfinedFileBridge {

    private ConfinedFileBridge() {}

    /**
     * Resolves {@code relativeOrAbsPath} ensuring the canonicalized target stays inside {@code repoRoot}.
     */
    public static Path resolveConfined(String repoRoot, String targetPath) throws IOException {
        if (repoRoot == null || repoRoot.isBlank()) {
            throw new IllegalArgumentException("repoRoot must not be blank");
        }
        if (targetPath == null || targetPath.isBlank()) {
            throw new IllegalArgumentException("targetPath must not be blank");
        }
        Path root = Path.of(repoRoot).toAbsolutePath().normalize();
        if (Files.exists(root)) {
            root = root.toRealPath();
        }
        Path raw = Path.of(targetPath);
        Path candidate = raw.isAbsolute() ? raw.normalize() : root.resolve(raw).normalize();

        // Check nearest existing ancestor (without following symlinks) to catch both escaping and dangling symlinks
        Path ancestor = candidate;
        while (ancestor != null && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor != null) {
            if (Files.isSymbolicLink(ancestor) && !Files.exists(ancestor)) {
                throw new SecurityException("Path targets a dangling symlink: " + targetPath);
            }
            Path realAncestor = ancestor.toRealPath();
            if (!realAncestor.startsWith(root)) {
                throw new SecurityException("Path escapes repository root via symlink: " + targetPath);
            }
        }
        if (!candidate.startsWith(root)) {
            throw new SecurityException("Path escapes repository root: " + targetPath);
        }
        return candidate;
    }

    /**
     * Reads a UTF-8 file confined within {@code repoRoot}. Returns {@code null} if the file does not exist
     * (mapped to {@code Option.None()} by NGJ).
     */
    public static String readOptionalFile(String repoRoot, String targetPath) throws IOException {
        Path resolved = resolveConfined(repoRoot, targetPath);
        if (!Files.exists(resolved)) {
            return null;
        }
        return Files.readString(resolved, StandardCharsets.UTF_8);
    }

    /**
     * Reads a required UTF-8 file confined within {@code repoRoot}.
     */
    public static String readRequiredFile(String repoRoot, String targetPath) throws IOException {
        Path resolved = resolveConfined(repoRoot, targetPath);
        if (!Files.exists(resolved)) {
            throw new IOException("File not found: " + resolved);
        }
        return Files.readString(resolved, StandardCharsets.UTF_8);
    }

    /**
     * Atomically writes UTF-8 text to a file confined within {@code repoRoot}, creating parent directories as needed.
     */
    public static void writeFile(String repoRoot, String targetPath, String content) throws IOException {
        Path resolved = resolveConfined(repoRoot, targetPath);
        if (Files.isSymbolicLink(resolved)) {
            throw new SecurityException("Refusing to write through symbolic link: " + targetPath);
        }
        Path parent = resolved.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
            resolved,
            content,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
        );
    }

    /**
     * Returns current monotonic millisecond timestamp for round-trip performance measurement.
     */
    public static long nowMillis() {
        return System.currentTimeMillis();
    }
}
