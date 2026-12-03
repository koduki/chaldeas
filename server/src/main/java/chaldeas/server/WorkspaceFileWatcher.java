package chaldeas.server;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Recursively watches {@code docs/} for external edits to {@code .dsl}, {@code .json}, and {@code .md}
 * files on a virtual thread, debouncing bursts and suppressing self-originated writes.
 */
public final class WorkspaceFileWatcher implements AutoCloseable {

    private static final long SELF_WRITE_SUPPRESS_MS = 600L;
    private static final long DEBOUNCE_WINDOW_MS = 120L;

    private final Path repoRoot;
    private final Path watchRoot;
    private final Consumer<String> onExternalChange;
    private final Map<WatchKey, Path> keyDirs = new ConcurrentHashMap<>();
    private final Map<String, Long> selfWriteUntil = new ConcurrentHashMap<>();
    private final Map<String, Long> lastNotifiedAt = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private WatchService watchService;
    private Thread workerThread;

    public WorkspaceFileWatcher(Path repoRoot, Path watchRoot, Consumer<String> onExternalChange) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.watchRoot = watchRoot.toAbsolutePath().normalize();
        this.onExternalChange = onExternalChange;
    }

    public void markSelfWrite(String pathOrFileName) {
        if (pathOrFileName == null || pathOrFileName.isBlank()) {
            return;
        }
        String normalized = normalizeSelfKey(pathOrFileName);
        selfWriteUntil.put(normalized, System.currentTimeMillis() + SELF_WRITE_SUPPRESS_MS);
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Files.createDirectories(watchRoot);
        this.watchService = FileSystems.getDefault().newWatchService();
        registerAll(watchRoot);
        this.workerThread = Thread.ofVirtual().name("chaldeas-fs-watcher").start(this::runLoop);
    }

    private void registerAll(Path start) throws IOException {
        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                if (name.equals(".chaldeas-cache") || name.equals("node_modules")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                WatchKey key = dir.register(
                    watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY
                );
                keyDirs.put(key, dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void runLoop() {
        while (running.get()) {
            WatchKey key;
            try {
                key = watchService.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                break;
            }
            Path dir = keyDirs.get(key);
            if (dir == null) {
                key.reset();
                continue;
            }
            long now = System.currentTimeMillis();
            for (WatchEvent<?> event : key.pollEvents()) {
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    continue;
                }
                Object ctx = event.context();
                if (!(ctx instanceof Path changed)) {
                    continue;
                }
                Path child = dir.resolve(changed).normalize();
                if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(child)) {
                    try {
                        registerAll(child);
                    } catch (IOException ignored) {
                    }
                    continue;
                }
                String relPath = toRepoRelative(child);
                if (!isTrackedAsset(relPath)) {
                    continue;
                }
                Long suppressUntil = selfWriteUntil.get(relPath);
                if (suppressUntil != null && now <= suppressUntil) {
                    continue;
                }
                Long prev = lastNotifiedAt.get(relPath);
                if (prev != null && (now - prev) < DEBOUNCE_WINDOW_MS) {
                    continue;
                }
                lastNotifiedAt.put(relPath, now);
                String payloadPath = formatNotificationPath(relPath);
                try {
                    onExternalChange.accept(payloadPath);
                } catch (Exception ignored) {
                }
            }
            if (!key.reset()) {
                keyDirs.remove(key);
            }
        }
    }

    private String toRepoRelative(Path p) {
        try {
            return repoRoot.relativize(p.toAbsolutePath().normalize()).toString().replace('\\', '/');
        } catch (Exception e) {
            return p.getFileName().toString();
        }
    }

    private static String normalizeSelfKey(String raw) {
        String clean = raw.trim().replace('\\', '/');
        if (clean.equals("workspace.dsl")) {
            return "docs/architecture/workspace.dsl";
        }
        if (clean.equals("workspace.json")) {
            return "docs/architecture/workspace.json";
        }
        return clean;
    }

    private static String formatNotificationPath(String relPath) {
        if (relPath.equals("docs/architecture/workspace.dsl")) {
            return "workspace.dsl";
        }
        if (relPath.equals("docs/architecture/workspace.json")) {
            return "workspace.json";
        }
        return relPath;
    }

    private static boolean isTrackedAsset(String relPath) {
        if (relPath.contains(".chaldeas-cache/")) {
            return false;
        }
        String lower = relPath.toLowerCase();
        return lower.endsWith(".dsl") || lower.endsWith(".json") || lower.endsWith(".md");
    }

    @Override
    public void close() {
        running.set(false);
        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException ignored) {
            }
        }
        if (workerThread != null) {
            workerThread.interrupt();
        }
    }
}
