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

        Path repoDsl = repoRoot.resolve("docs/architecture/workspace.dsl");
        Files.createDirectories(repoDsl.getParent());
        Files.writeString(repoDsl, originalDsl, StandardCharsets.UTF_8);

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

            // 4. Bootstrap session token and load workspace over REST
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

            // 6. External edit to workspace.dsl triggers workspace/changed push notification
            Files.writeString(repoDsl, originalDsl + "\n// external edit\n", StandardCharsets.UTF_8);
            String notifMsg = incoming.poll(5, TimeUnit.SECONDS);
            assertNotNull(notifMsg, "Expected workspace/changed push notification after external DSL edit");
            JsonNode notifJson = MAPPER.readTree(notifMsg);
            assertEquals("workspace/changed", notifJson.path("method").asText());
            assertEquals("workspace.dsl", notifJson.path("params").path("file").asText());

            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
        }
    }
}
