package com.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
class DebugLogTest {
    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/debuglog-" + System.nanoTime() + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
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
    void adminCanSwitchDebugLoggingOnAndSeeTimingsAndOthersCannot() throws Exception {
        HttpClient admin = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(admin, "POST", "/api/auth/register", "{\"username\":\"boss\",\"password\":\"secret-pass\"}");
        HttpClient other = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(other, "POST", "/api/auth/register", "{\"username\":\"someone\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(admin, "POST", "/rune/api/worlds", "{\"name\":\"W\"}").body()).path("id").asLong();
        long lang = om.readTree(send(admin, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Elven\"}").body()).path("id").asLong();

        assertTrue(send(other, "GET", "/rune/api/admin/debug", null).statusCode() >= 400, "admins only");
        assertTrue(send(other, "POST", "/rune/api/admin/debug", "{\"on\":true}").statusCode() >= 400, "admins only");
        assertFalse(om.readTree(send(admin, "GET", "/rune/api/admin/debug", null).body()).path("on").asBoolean(), "off by default");

        send(admin, "GET", "/rune/api/languages/" + lang + "/words", null);
        assertEquals(0, om.readTree(send(admin, "GET", "/rune/api/admin/log?level=DEBUG", null).body()).size(), "nothing is logged while it is off");

        JsonNode on = om.readTree(send(admin, "POST", "/rune/api/admin/debug", "{\"on\":true}").body());
        assertTrue(on.path("on").asBoolean() && on.path("until").asLong() > System.currentTimeMillis());
        send(admin, "POST", "/rune/api/languages/" + lang + "/edit", "{\"entity\":\"word\",\"action\":\"CREATE\",\"payload\":{\"gloss\":\"tree\",\"pos\":\"noun\",\"form\":\"im\",\"year\":10}}");
        send(admin, "GET", "/rune/api/languages/" + lang + "/words", null);
        send(admin, "GET", "/rune/api/languages/" + lang + "/words", null);

        JsonNode log = om.readTree(send(admin, "GET", "/rune/api/admin/log?level=DEBUG&limit=100", null).body());
        String all = log.toString();
        assertTrue(all.contains("on for 4 hours"), all);
        assertTrue(all.contains("GET /rune/api/languages/" + lang + "/words") && all.contains("queries") && all.contains("in the database"), "request timings: " + all);
        assertTrue(all.contains("Worked out from scratch"), "dictionary build: " + all);
        assertTrue(all.contains("Served from the kept copy"), "cache hit: " + all);
        for (JsonNode e : log) if (e.path("message").asText().startsWith("Worked out")) {
            String detail = om.readTree(send(admin, "GET", "/rune/api/admin/log/" + e.path("id").asLong(), null).body()).path("detail").asText();
            assertTrue(detail.contains("sound changes on the words") && detail.contains("database:"), detail);
        }

        send(admin, "POST", "/rune/api/admin/debug", "{\"on\":false}");
        int before = om.readTree(send(admin, "GET", "/rune/api/admin/log?level=DEBUG&limit=500", null).body()).size();
        send(admin, "GET", "/rune/api/languages/" + lang + "/words", null);
        assertEquals(before, om.readTree(send(admin, "GET", "/rune/api/admin/log?level=DEBUG&limit=500", null).body()).size(), "off again: nothing new");
    }
}
