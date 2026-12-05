package chaldeas.adapters;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Confined host adapter for discovering, reading, and saving Markdown specs and ADRs under {@code docs/}.
 */
public final class DocsBridge {

    private static final ObjectMapper MAPPER = new ObjectMapper()
        .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private DocsBridge() {}

    /**
     * Lists all Markdown documents under {@code <repoRoot>/docs/} in deterministic sorted path order
     * and returns a JSON payload {@code {"files": [...]}} matching NGJ {@code RawDocsSnapshot}.
     */
    public static String listMarkdownDocsJson(String repoRoot) throws IOException {
        Path docsDir = ConfinedFileBridge.resolveConfined(repoRoot, "docs");
        Path root = Path.of(repoRoot).toAbsolutePath().normalize();
        if (Files.exists(root)) {
            root = root.toRealPath();
        }

        List<Map<String, Object>> files = new ArrayList<>();
        if (Files.isDirectory(docsDir)) {
            List<Path> mdPaths;
            try (Stream<Path> walk = Files.walk(docsDir)) {
                mdPaths = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".md"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            }
            for (Path p : mdPaths) {
                Path realPath = p.toRealPath();
                if (!realPath.startsWith(root)) {
                    // Never read or expose symlinks escaping repoRoot during catalog discovery.
                    continue;
                }
                String relPath = root.relativize(realPath).toString().replace('\\', '/');
                String content = Files.readString(realPath, StandardCharsets.UTF_8);
                long lastModifiedMs = Files.getLastModifiedTime(realPath).toMillis();

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("path", relPath);
                item.put("content", content);
                item.put("lastModifiedMs", lastModifiedMs);
                files.add(item);
            }
        }

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("files", files);
        return MAPPER.writeValueAsString(snapshot);
    }

    /**
     * Reads a Markdown file strictly confined under {@code docs/*.md}.
     */
    public static String readMarkdownDoc(String repoRoot, String docRelPath) throws IOException {
        String normalized = validateMarkdownDocPath(docRelPath);
        return ConfinedFileBridge.readRequiredFile(repoRoot, normalized);
    }

    /**
     * Writes a Markdown file strictly confined under {@code docs/*.md}.
     */
    public static void writeMarkdownDoc(String repoRoot, String docRelPath, String content) throws IOException {
        String normalized = validateMarkdownDocPath(docRelPath);
        ConfinedFileBridge.writeFile(repoRoot, normalized, content);
    }

    static String validateMarkdownDocPath(String docRelPath) {
        if (docRelPath == null || docRelPath.isBlank()) {
            throw new IllegalArgumentException("Document path must not be blank");
        }
        String clean = docRelPath.trim().replace('\\', '/');
        while (clean.startsWith("./")) {
            clean = clean.substring(2);
        }
        if (clean.startsWith("/") || clean.contains("..")) {
            throw new SecurityException("Document path must be relative inside docs/: " + docRelPath);
        }
        if (!clean.startsWith("docs/") || !clean.toLowerCase().endsWith(".md")) {
            throw new SecurityException("Document path must be confined to docs/**/*.md: " + docRelPath);
        }
        return clean;
    }
}
