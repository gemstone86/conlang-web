package com.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RestoreDeletedWordTest {
    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/restore-" + System.nanoTime()
                + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
    }

    @LocalServerPort
    int port;
    private final ObjectMapper om = new ObjectMapper();

    private HttpResponse<String> send(HttpClient c, String method, String path, String json) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private long edit(HttpClient c, long lang, String entity, String action, Long id, String payload) throws Exception {
        HttpResponse<String> r = send(c, "POST", "/rune/api/languages/" + lang + "/edit", "{\"entity\":\"" + entity + "\",\"action\":\"" + action + "\""
                + (id == null ? "" : ",\"entityId\":" + id) + ",\"payload\":" + payload + "}");
        assertEquals(200, r.statusCode(), r.body());
        return om.readTree(r.body()).path("id").asLong();
    }

    @Test
    void aDeletedWordComesBackFromTheEditLogWithItsFormsEvenAfterOtherEdits() throws Exception {
        HttpClient c = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(c, "POST", "/api/auth/register", "{\"username\":\"restorer\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(c, "POST", "/rune/api/worlds", "{\"name\":\"Restore\"}").body()).path("id").asLong();
        long lang = om.readTree(send(c, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Elven\"}").body()).path("id").asLong();
        long tree = edit(c, lang, "word", "CREATE", null, "{\"gloss\":\"tree\",\"pos\":\"noun\",\"form\":\"im\",\"year\":10}");
        edit(c, lang, "form", "CREATE", null, "{\"word_id\":" + tree + ",\"label\":\"plural\",\"form\":\"imoi\",\"year\":10}");
        edit(c, lang, "word", "DELETE", tree, "{}");
        // plenty of other edits afterwards: Undo could no longer reach the deletion, Restore can
        for (int i = 0; i < 3; i++) edit(c, lang, "word", "CREATE", null, "{\"gloss\":\"w" + i + "\",\"pos\":\"noun\",\"form\":\"a" + i + "\",\"year\":10}");

        JsonNode log = om.readTree(send(c, "GET", "/rune/api/languages/" + lang + "/log", null).body());
        JsonNode del = null;
        for (JsonNode e : log) if (e.path("action").asText().equals("DELETE")) del = e;
        assertTrue(del != null && del.path("label").asText().startsWith("tree"), "the log says which word: " + log);

        HttpResponse<String> r = send(c, "POST", "/rune/api/languages/" + lang + "/log/" + del.path("id").asLong() + "/restore", "{}");
        assertEquals(200, r.statusCode(), r.body());
        String hist = send(c, "GET", "/rune/api/words/" + tree + "/history", null).body();
        assertTrue(hist.contains("\"gloss\":\"tree\"") && hist.contains("imoi"), "the word and its own form are back: " + hist);
        // the deletion row is gone, so it can't be restored twice
        assertEquals(404, send(c, "POST", "/rune/api/languages/" + lang + "/log/" + del.path("id").asLong() + "/restore", "{}").statusCode());
    }
}
