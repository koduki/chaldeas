package chaldeas.adapters;

import com.structurizr.Workspace;
import com.structurizr.view.ElementStyle;
import com.structurizr.view.Theme;
import com.structurizr.view.ThemeUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and caches Structurizr themes locally so remote HTTP(S) themes work offline
 * and never block or break workspace rendering when unreachable.
 */
public final class ThemeCacheResolver {

    private static final ConcurrentHashMap<String, Theme> MEMORY_CACHE = new ConcurrentHashMap<>();
    private static final Duration HTTP_TIMEOUT = Duration.ofMillis(2500);
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
        .connectTimeout(HTTP_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private ThemeCacheResolver() {}

    public static void resolveThemes(Workspace workspace, String dslFilePath) {
        if (workspace == null) {
            return;
        }
        Path dslDir = resolveDslDir(dslFilePath);
        Path repoRoot = resolveRepoRoot(dslDir);
        Path cacheDir = repoRoot != null ? repoRoot.resolve(".chaldeas-cache/themes") : null;

        if (dslDir != null) {
            Path localThemesDir = dslDir.resolve("themes");
            if (Files.isDirectory(localThemesDir)) {
                try {
                    ThemeUtils.installThemes(localThemesDir.toFile());
                } catch (Exception ignored) {
                }
            }
        }

        String[] themes = workspace.getViews().getConfiguration().getThemes();
        if (themes == null || themes.length == 0) {
            return;
        }

        for (String themeRef : themes) {
            if (themeRef == null || themeRef.isBlank()) {
                continue;
            }
            String trimmed = themeRef.trim();
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                Theme resolved = resolveRemoteTheme(trimmed, cacheDir);
                if (resolved != null) {
                    workspace.getViews().getConfiguration().getStyles().addStylesFromTheme(resolved);
                }
            } else if (dslDir != null) {
                Theme localTheme = resolveLocalNamedOrFileTheme(trimmed, dslDir);
                if (localTheme != null) {
                    workspace.getViews().getConfiguration().getStyles().addStylesFromTheme(localTheme);
                }
            }
        }
    }

    private static Theme resolveRemoteTheme(String url, Path cacheDir) {
        Theme cached = MEMORY_CACHE.get(url);
        if (cached != null) {
            return cached;
        }

        String cacheKey = sha256Hex(url);
        Path cacheFile = cacheDir != null ? cacheDir.resolve(cacheKey + ".json") : null;

        if (cacheFile != null && Files.isRegularFile(cacheFile)) {
            try {
                String json = Files.readString(cacheFile, StandardCharsets.UTF_8);
                Theme parsed = parseAndRewriteIcons(json, url);
                if (parsed != null) {
                    MEMORY_CACHE.put(url, parsed);
                    return parsed;
                }
            } catch (Exception ignored) {
            }
        }

        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(HTTP_TIMEOUT)
                .header("Accept", "application/json, text/plain")
                .GET()
                .build();
            HttpResponse<String> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && resp.body() != null && !resp.body().isBlank()) {
                Theme parsed = parseAndRewriteIcons(resp.body(), url);
                if (parsed != null) {
                    MEMORY_CACHE.put(url, parsed);
                    if (cacheFile != null) {
                        try {
                            Files.createDirectories(cacheFile.getParent());
                            Files.writeString(cacheFile, resp.body(), StandardCharsets.UTF_8);
                        } catch (Exception ignored) {
                        }
                    }
                    return parsed;
                }
            }
        } catch (Exception ignored) {
            // Gracefully degrade when offline or upstream theme server is unreachable
        }
        return null;
    }

    private static Theme resolveLocalNamedOrFileTheme(String ref, Path dslDir) {
        try {
            Path candidate = dslDir.resolve(ref).normalize();
            if (Files.isRegularFile(candidate)) {
                return ThemeUtils.fromJson(Files.readString(candidate, StandardCharsets.UTF_8));
            }
            Path installed = dslDir.resolve("themes").resolve(ref).resolve("theme.json").normalize();
            if (Files.isRegularFile(installed)) {
                return ThemeUtils.fromJson(Files.readString(installed, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static Theme parseAndRewriteIcons(String json, String sourceUrl) throws Exception {
        Theme theme = ThemeUtils.fromJson(json);
        if (theme == null || theme.getElements() == null) {
            return theme;
        }
        int lastSlash = sourceUrl.lastIndexOf('/');
        String baseUrl = lastSlash > 0 ? sourceUrl.substring(0, lastSlash + 1) : sourceUrl;
        for (ElementStyle style : theme.getElements()) {
            String icon = style.getIcon();
            if (icon != null && !icon.isBlank()
                && !icon.startsWith("http://")
                && !icon.startsWith("https://")
                && !icon.startsWith("data:image")) {
                style.setIcon(baseUrl + icon);
            }
        }
        return theme;
    }

    private static Path resolveDslDir(String dslFilePath) {
        if (dslFilePath == null || dslFilePath.isBlank()) {
            return null;
        }
        Path p = Path.of(dslFilePath).toAbsolutePath().normalize();
        return Files.isDirectory(p) ? p : p.getParent();
    }

    private static Path resolveRepoRoot(Path dslDir) {
        if (dslDir == null) {
            return null;
        }
        String normalized = dslDir.toString().replace('\\', '/');
        if (normalized.endsWith("/docs/architecture") && dslDir.getParent() != null && dslDir.getParent().getParent() != null) {
            return dslDir.getParent().getParent();
        }
        return dslDir;
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
