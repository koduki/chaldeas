package chaldeas.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ChaldeasServerIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void servesSecurityCheckedRestAndWebSocketJsonRpcWithFileWatchPush(@TempDir Path repoRoot) throws Exception {
        Path dogfoodDsl = Path.of("../docs/architecture/workspace.dsl").toAbsolutePath().normalize();
        String originalDsl = Files.readString(dogfoodDsl, StandardCharsets.UTF_8);
        Path dogfoodTheme = Path.of("../docs/architecture/themes/cloud-icons.json").toAbsolutePath().normalize();

        Path repoDsl = repoRoot.resolve("docs/architecture/workspace.dsl");
        Files.createDirectories(repoDsl.getParent());
        Files.writeString(repoDsl, originalDsl, StandardCharsets.UTF_8);

        Path repoTheme = repoRoot.resolve("docs/architecture/themes/cloud-icons.json");
        Files.createDirectories(repoTheme.getParent());
        Files.copy(dogfoodTheme, repoTheme);

        Path overviewMd = repoRoot.resolve("docs/specs/01-overview.md");
        Files.createDirectories(overviewMd.getParent());
        Files.writeString(overviewMd, "# Overview\n\n:::c4-view{key=\"SystemContext\" theme=\"c4\"}\n", StandardCharsets.UTF_8);

        Path adrMd = repoRoot.resolve("docs/adr/0001-arch.md");
        Files.createDirectories(adrMd.getParent());
        Files.writeString(adrMd, "# ADR-0001: Arch\n\n- Status: Accepted\n", StandardCharsets.UTF_8);

        try (ChaldeasServer server = new ChaldeasServer(repoRoot, "127.0.0.1", 0, null, null)) {
            int port = server.start();
            String baseUrl = "http://127.0.0.1:" + port;
            HttpClient http = HttpClient.newHttpClient();

            // 1. Health endpoint works without auth
            HttpResponse<String> health = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, health.statusCode());
            assertEquals("ok", MAPPER.readTree(health.body()).path("status").asText());

            // 2. Unauthorized API call rejected (401)
            HttpResponse<String> unauth = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/workspace")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(401, unauth.statusCode());

            // 3. Cross-origin request rejected (403)
            HttpResponse<String> evilOrigin = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/session"))
                    .header("Origin", "https://evil.example")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(403, evilOrigin.statusCode());

            // 4. Bootstrap session token and load workspace & docs over REST
            HttpResponse<String> sessionResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/session")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, sessionResp.statusCode());
            String token = MAPPER.readTree(sessionResp.body()).path("token").asText();
            assertFalse(token.isBlank());

            HttpResponse<String> wsResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/workspace?viewKey=Containers"))
                    .header("X-Chaldeas-Token", token)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, wsResp.statusCode());
            JsonNode loaded = MAPPER.readTree(wsResp.body());
            assertEquals("Containers", loaded.path("state").path("activeViewKey").asText());

            HttpResponse<String> docsCatalogResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/docs"))
                    .header("X-Chaldeas-Token", token)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, docsCatalogResp.statusCode());
            JsonNode catalog = MAPPER.readTree(docsCatalogResp.body());
            assertEquals(1, catalog.path("specs").size());
            assertEquals(1, catalog.path("adrs").size());

            HttpResponse<String> docGetResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/docs/content?path=docs/specs/01-overview.md"))
                    .header("X-Chaldeas-Token", token)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, docGetResp.statusCode());
            assertEquals("Overview", MAPPER.readTree(docGetResp.body()).path("title").asText());

            String putDocBody = MAPPER.writeValueAsString(java.util.Map.of(
                "path", "docs/specs/01-overview.md",
                "content", "# Updated Overview\n\n:::c4-view{key=\"Production-Detail\" theme=\"cloud\"}\n"
            ));
            HttpResponse<String> docPutResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/docs/content"))
                    .header("X-Chaldeas-Token", token)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(putDocBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, docPutResp.statusCode());
            assertEquals("Updated Overview", MAPPER.readTree(docPutResp.body()).path("title").asText());

            HttpResponse<String> traversalResp = http.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/api/docs/content?path=../secret.md"))
                    .header("X-Chaldeas-Token", token)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(403, traversalResp.statusCode());

            // 5. Connect WebSocket JSON-RPC 2.0 with valid session token
            BlockingQueue<String> incoming = new LinkedBlockingQueue<>();
            StringBuilder frameBuf = new StringBuilder();
            WebSocket ws = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws?token=" + token), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        frameBuf.append(data);
                        if (last) {
                            incoming.offer(frameBuf.toString());
                            frameBuf.setLength(0);
                        }
                        webSocket.request(1);
                        return CompletableFuture.completedFuture(null);
                    }
                })
                .get(5, TimeUnit.SECONDS);

            // Send JSON-RPC workspace/load
            ws.sendText("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"workspace/load\",\"params\":{\"viewKey\":\"SystemContext\"}}", true)
                .get(5, TimeUnit.SECONDS);
            String rpcReply = incoming.poll(5, TimeUnit.SECONDS);
            assertNotNull(rpcReply, "Expected JSON-RPC reply over WebSocket");
            JsonNode rpcJson = MAPPER.readTree(rpcReply);
            assertEquals(1, rpcJson.path("id").asInt());
            assertEquals("SystemContext", rpcJson.path("result").path("state").path("activeViewKey").asText());

            // Send JSON-RPC docs/catalog and docs/load
            ws.sendText("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"docs/catalog\",\"params\":{}}", true)
                .get(5, TimeUnit.SECONDS);
            JsonNode wsCatalogReply = MAPPER.readTree(incoming.poll(5, TimeUnit.SECONDS));
            assertEquals(2, wsCatalogReply.path("id").asInt());
            assertEquals("Updated Overview", wsCatalogReply.path("result").path("specs").get(0).path("title").asText());

            ws.sendText("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"docs/load\",\"params\":{\"path\":\"docs/specs/01-overview.md\"}}", true)
                .get(5, TimeUnit.SECONDS);
            JsonNode wsDocReply = MAPPER.readTree(incoming.poll(5, TimeUnit.SECONDS));
            assertEquals(3, wsDocReply.path("id").asInt());
            assertEquals("Production-Detail", wsDocReply.path("result").path("embeddedViews").get(0).path("viewKey").asText());

            // 6. External edit to workspace.dsl triggers workspace/changed push notification
            Files.writeString(repoDsl, originalDsl + "\n// external edit\n", StandardCharsets.UTF_8);
            String notifMsg = incoming.poll(5, TimeUnit.SECONDS);
            assertNotNull(notifMsg, "Expected workspace/changed push notification after external DSL edit");
            JsonNode notifJson = MAPPER.readTree(notifMsg);
            assertEquals("workspace/changed", notifJson.path("method").asText());
            assertEquals("workspace.dsl", notifJson.path("params").path("file").asText());

            // Wait past 600ms self-write suppression window from earlier PUT /api/docs/content
            Thread.sleep(750L);
            Files.writeString(overviewMd, "# Externally Edited Overview\n", StandardCharsets.UTF_8);
            String mdNotifMsg = incoming.poll(5, TimeUnit.SECONDS);
            assertNotNull(mdNotifMsg, "Expected workspace/changed push notification after external Markdown edit");
            JsonNode mdNotifJson = MAPPER.readTree(mdNotifMsg);
            assertEquals("workspace/changed", mdNotifJson.path("method").asText());
            assertEquals("docs/specs/01-overview.md", mdNotifJson.path("params").path("file").asText());

            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
        }
    }
}
