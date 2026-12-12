package dev.lupa.server.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lupa.server.agents.AgentDirectory;
import dev.lupa.server.audit.AuditLog;
import dev.lupa.server.events.EventLog;
import dev.lupa.server.probes.ProbeBook;
import dev.lupa.server.storage.JsonLines;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Changing a password through the web interface's endpoints: who may, what it ends, what it records. */
class PasswordChangeTest {
    private static final String START_TOKEN = "admintoken_0123456789";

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
        users.add("admin:" + START_TOKEN);
        Accounts accounts = new Accounts(new JsonLines(folder.resolve("accounts.jsonl")), new JsonLines(folder.resolve("sessions.jsonl")));
        accounts.create("ayla", "long-password-1", List.of(), true);
        accounts.create("boris", "boris-password-1", List.of("shop"), true);
        ProbeBook book = new ProbeBook(new JsonLines(folder.resolve("probes.jsonl")));
        EventLog events = new EventLog(new JsonLines(folder.resolve("events.jsonl")), 1000);
        HttpApi api = new HttpApi(book, events, new AuditLog(new JsonLines(folder.resolve("audit.jsonl"))),
                new AgentDirectory(), users, accounts, "agentkey_0123456789");
        api.start("127.0.0.1", port, null);
        base = "http://127.0.0.1:" + port;
    }

    private HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + token);
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String signIn(String name, String password) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/session"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"" + name + "\",\"password\":\"" + password + "\"}")).build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        String body = response.body();
        int start = body.indexOf("s_");
        return body.substring(start, body.indexOf('"', start));
    }

    @Test
    void aPersonChangesTheirOwnPasswordAndTheOtherSessionsEnd() throws Exception {
        String here = signIn("ayla", "long-password-1");
        String elsewhere = signIn("ayla", "long-password-1");
        assertEquals(403, call("POST", "/me/password", here, "{\"current\":\"wrong-password\",\"password\":\"new-password-22\"}").statusCode());
        assertEquals(200, call("POST", "/me/password", here, "{\"current\":\"long-password-1\",\"password\":\"new-password-22\"}").statusCode());
        assertEquals(200, call("GET", "/me", here, null).statusCode());
        assertEquals(401, call("GET", "/me", elsewhere, null).statusCode());
        signIn("ayla", "new-password-22");
        String audit = Files.readString(folder.resolve("audit.jsonl"));
        assertTrue(audit.contains("account.password"), audit);
        assertTrue(!audit.contains("new-password-22") && !audit.contains("long-password-1"), "no password reaches the audit trail");
    }

    @Test
    void aTooShortNewPasswordIsRefusedWithAReason() throws Exception {
        String here = signIn("ayla", "long-password-1");
        HttpResponse<String> response = call("POST", "/me/password", here, "{\"current\":\"long-password-1\",\"password\":\"short\"}");
        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("at least 8 characters"), response.body());
    }

    @Test
    void aTokenGivenAtStartHasNoPasswordToChange() throws Exception {
        assertEquals(400, call("POST", "/me/password", START_TOKEN, "{\"current\":\"x\",\"password\":\"new-password-22\"}").statusCode());
    }

    @Test
    void anAdministratorSetsAnotherPersonsPasswordAndTheirSessionsEnd() throws Exception {
        String boris = signIn("boris", "boris-password-1");
        assertEquals(200, call("GET", "/me", boris, null).statusCode());
        assertEquals(403, call("POST", "/people/ayla/password", boris, "{\"password\":\"reset-password-33\"}").statusCode());
        String admin = signIn("ayla", "long-password-1");
        assertEquals(200, call("POST", "/people/boris/password", admin, "{\"password\":\"reset-password-33\"}").statusCode());
        assertEquals(401, call("GET", "/me", boris, null).statusCode());
        signIn("boris", "reset-password-33");
        assertEquals(404, call("POST", "/people/nobody/password", admin, "{\"password\":\"reset-password-33\"}").statusCode());
        assertEquals(400, call("POST", "/people/ayla/password", admin, "{\"password\":\"reset-password-33\"}").statusCode());
        assertTrue(Files.readString(folder.resolve("audit.jsonl")).contains("set by an administrator"));
    }
}
