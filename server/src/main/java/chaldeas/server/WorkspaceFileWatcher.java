package chaldeas.server;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Watches {@code docs/architecture/} for external edits to {@code workspace.dsl} and {@code workspace.json}
 * on a virtual thread, debouncing bursts and suppressing self-originated writes.
 */
public final class WorkspaceFileWatcher implements AutoCloseable {

    private static final long SELF_WRITE_SUPPRESS_MS = 500L;
    private static final long DEBOUNCE_WINDOW_MS = 120L;

    private final Path watchDir;
    private final Set<String> watchedFileNames;
    private final Consumer<String> onExternalChange;
    private final Map<String, Long> selfWriteUntil = new ConcurrentHashMap<>();
    private final Map<String, Long> lastNotifiedAt = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private WatchService watchService;
    private Thread workerThread;

    public WorkspaceFileWatcher(Path watchDir, Set<String> watchedFileNames, Consumer<String> onExternalChange) {
        this.watchDir = watchDir.toAbsolutePath().normalize();
        this.watchedFileNames = Set.copyOf(watchedFileNames);
        this.onExternalChange = onExternalChange;
    }

    public void markSelfWrite(String fileName) {
        selfWriteUntil.put(fileName, System.currentTimeMillis() + SELF_WRITE_SUPPRESS_MS);
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Files.createDirectories(watchDir);
        this.watchService = FileSystems.getDefault().newWatchService();
        watchDir.register(
            watchService,
            StandardWatchEventKinds.ENTRY_CREATE,
            StandardWatchEventKinds.ENTRY_MODIFY
        );
        this.workerThread = Thread.ofVirtual().name("chaldeas-fs-watcher").start(this::runLoop);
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
            long now = System.currentTimeMillis();
            for (WatchEvent<?> event : key.pollEvents()) {
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    continue;
                }
                Object ctx = event.context();
                if (!(ctx instanceof Path changed)) {
                    continue;
                }
                String fileName = changed.getFileName().toString();
                if (!watchedFileNames.contains(fileName)) {
                    continue;
                }
                Long suppressUntil = selfWriteUntil.get(fileName);
                if (suppressUntil != null && now <= suppressUntil) {
                    continue;
                }
                Long prev = lastNotifiedAt.get(fileName);
                if (prev != null && (now - prev) < DEBOUNCE_WINDOW_MS) {
                    continue;
                }
                lastNotifiedAt.put(fileName, now);
                try {
                    onExternalChange.accept(fileName);
                } catch (Exception ignored) {
                    // Keep watcher alive even if a broadcast fails
                }
            }
            if (!key.reset()) {
                break;
            }
        }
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
