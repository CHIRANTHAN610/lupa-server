package dev.lupa.server.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lupa.server.agents.AgentDirectory;
import dev.lupa.server.audit.AuditLog;
import dev.lupa.server.discover.Discovery;
import dev.lupa.server.events.EventLog;
import dev.lupa.server.probes.ProbeBook;
import dev.lupa.server.storage.JsonLines;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every handler that reads a request body stops at the same limit, the connect handler included. */
class BodyLimitTest {
    private static final String TOKEN = "admintoken_0123456789";

    @TempDir
    Path folder;
    private String base;

    @BeforeEach
    void startServer() throws Exception {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        Users users = new Users();
        users.add("admin:" + TOKEN);
        ProbeBook book = new ProbeBook(new JsonLines(folder.resolve("probes.jsonl")));
        EventLog events = new EventLog(new JsonLines(folder.resolve("events.jsonl")), 1000);
        HttpApi api = new HttpApi(book, events, new AuditLog(new JsonLines(folder.resolve("audit.jsonl"))),
                new AgentDirectory(), users,
                new Accounts(new JsonLines(folder.resolve("accounts.jsonl")), new JsonLines(folder.resolve("sessions.jsonl"))),
                "agentkey_0123456789");
        api.discovery(new Discovery(false, folder, "http://127.0.0.1:" + port, "agentkey_0123456789"));
        api.start("127.0.0.1", port, null);
        base = "http://127.0.0.1:" + port;
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theConnectHandlerRefusesABodyOverTheLimit() throws Exception {
        String big = "{\"app\":\"" + "a".repeat(4_100_000) + "\"}"; // valid JSON, larger than the limit
        HttpResponse<String> response = post("/discover", big);
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("request body is too large"), response.body());
    }

    @Test
    void theConnectHandlerStillAcceptsASmallBody() throws Exception {
        HttpResponse<String> response = post("/discover", "{\"disconnect\":\"nobody\"}");
        assertEquals(404, response.statusCode());
        assertTrue(response.body().contains("there is no such instance"), response.body());
    }
}
