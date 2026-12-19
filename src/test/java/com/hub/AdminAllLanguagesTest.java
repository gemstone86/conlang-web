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
class AdminAllLanguagesTest {
    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/alllangs-" + System.nanoTime() + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
    }

    @LocalServerPort
    int port;
    private final ObjectMapper om = new ObjectMapper();

    private HttpResponse<String> send(HttpClient c, String method, String path, String json) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json");
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void anAdminSeesEveryLanguageReadOnlyUntilTheyGiveThemselvesFullAccess() throws Exception {
        HttpClient admin = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(admin, "POST", "/api/auth/register", "{\"username\":\"boss\",\"password\":\"secret-pass\"}");
        HttpClient ann = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(ann, "POST", "/api/auth/register", "{\"username\":\"ann\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(ann, "POST", "/rune/api/worlds", "{\"name\":\"Anns world\"}").body()).path("id").asLong();
        long lang = om.readTree(send(ann, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Secret tongue\"}").body()).path("id").asLong();
        String edit = "{\"entity\":\"word\",\"action\":\"CREATE\",\"payload\":{\"gloss\":\"sun\",\"pos\":\"noun\",\"form\":\"sol\",\"year\":1}}";
        assertEquals(200, send(ann, "POST", "/rune/api/languages/" + lang + "/edit", edit).statusCode());

        // the list is for admins only, and shows who made what
        assertTrue(send(ann, "GET", "/api/admin/languages", null).statusCode() >= 400);
        JsonNode list = om.readTree(send(admin, "GET", "/api/admin/languages", null).body()).path("languages");
        assertEquals(1, list.size());
        assertEquals("Secret tongue", list.get(0).path("name").asText());
        assertEquals("ann", list.get(0).path("owner").asText());
        assertEquals(1, list.get(0).path("words").asInt());

        // read yes, write no
        assertEquals(200, send(admin, "GET", "/rune/api/languages/" + lang + "/words", null).statusCode());
        assertEquals(403, send(admin, "POST", "/rune/api/languages/" + lang + "/edit", edit).statusCode());
        // the sidebar gets Ann's world only when asked for from the dashboard
        assertEquals(0, om.readTree(send(admin, "GET", "/rune/api/worlds", null).body()).size());
        JsonNode ws = om.readTree(send(admin, "GET", "/rune/api/worlds?adminLang=" + lang, null).body());
        assertEquals(1, ws.size());
        assertTrue(ws.get(0).path("admin_view").asBoolean());
        assertEquals(1, ws.get(0).path("languages").get(0).path("level").asInt());

        // only an admin can switch the mode; with it on the admin may edit, and off again they may not
        assertTrue(send(ann, "POST", "/api/admin/edit-mode", "{\"full\":true}").statusCode() >= 400);
        assertEquals(403, send(admin, "POST", "/rune/api/languages/" + lang + "/edit", edit).statusCode(), "Ann's attempt changed nothing");
        assertTrue(om.readTree(send(admin, "POST", "/api/admin/edit-mode", "{\"full\":true}").body()).path("full").asBoolean());
        assertEquals(200, send(admin, "POST", "/rune/api/languages/" + lang + "/edit", edit).statusCode());
        assertEquals(3, om.readTree(send(admin, "GET", "/rune/api/worlds?adminLang=" + lang, null).body()).get(0).path("languages").get(0).path("level").asInt());
        send(admin, "POST", "/api/admin/edit-mode", "{\"full\":false}");
        assertEquals(403, send(admin, "POST", "/rune/api/languages/" + lang + "/edit", edit).statusCode());
        // an ordinary user still can't see Ann's private language
        HttpClient bob = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(bob, "POST", "/api/auth/register", "{\"username\":\"bob\",\"password\":\"secret-pass\"}");
        assertEquals(404, send(bob, "GET", "/rune/api/languages/" + lang + "/words", null).statusCode());
    }
}
