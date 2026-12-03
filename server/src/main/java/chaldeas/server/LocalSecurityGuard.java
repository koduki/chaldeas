package chaldeas.server;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

/**
 * Localhost security guard defending against CSRF, DNS rebinding, and Cross-Site WebSocket Hijacking.
 */
public final class LocalSecurityGuard {

    private final String sessionToken;
    private final Set<String> allowedOrigins;

    public LocalSecurityGuard(int port, String extraDevOrigin) {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        this.sessionToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        Set<String> origins = new HashSet<>();
        origins.add("http://127.0.0.1:" + port);
        origins.add("http://localhost:" + port);
        if (extraDevOrigin != null && !extraDevOrigin.isBlank()) {
            origins.add(extraDevOrigin.trim());
        }
        this.allowedOrigins = Set.copyOf(origins);
    }

    public String sessionToken() {
        return sessionToken;
    }

    public boolean isOriginAllowed(String originHeader) {
        if (originHeader == null || originHeader.isBlank()) {
            return true;
        }
        return allowedOrigins.contains(originHeader.trim());
    }

    public boolean isHostAllowed(String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return false;
        }
        String lower = hostHeader.trim().toLowerCase();
        return lower.equals("localhost")
            || lower.startsWith("localhost:")
            || lower.equals("127.0.0.1")
            || lower.startsWith("127.0.0.1:")
            || lower.equals("[::1]")
            || lower.startsWith("[::1]:");
    }

    public boolean isTokenValid(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
            sessionToken.getBytes(StandardCharsets.UTF_8),
            candidate.trim().getBytes(StandardCharsets.UTF_8)
        );
    }
}
