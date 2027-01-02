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
import tools.jackson.databind.json.JsonMapper;

/** The admins are warned when the maps take more space than a limit (500 MB until they change it). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MapStorageTest {

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/mapstorage-" + System.nanoTime()
                + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
    }

    @LocalServerPort
    int port;

    private final JsonMapper json = JsonMapper.builder().build();

    private HttpResponse<String> send(HttpClient c, String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", "application/json").header("X-Eon-Request", "1");
        return c.send((body == null ? b.method(method, HttpRequest.BodyPublishers.noBody()) : b.method(method, HttpRequest.BodyPublishers.ofString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void warnsTheAdminsWhenTheMapsPassTheLimit() throws Exception {
        HttpClient admin = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        HttpClient member = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(admin, "POST", "/api/auth/register", "{\"username\":\"boss\",\"password\":\"secret-pass\"}");
        send(member, "POST", "/api/auth/register", "{\"username\":\"someone\",\"password\":\"secret-pass\"}");

        JsonNode st = json.readTree(send(admin, "GET", "/weather/api/storage", null).body());
        assertEquals(500, st.path("limitMb").asInt(), "500 MB until the admin changes it");
        assertTrue(st.path("bytes").asLong() > 1_000_000, "the standard map takes a few MB: " + st);
        assertFalse(st.path("over").asBoolean());
        assertTrue(st.path("maps").size() >= 1);
        assertFalse(json.readTree(send(admin, "GET", "/weather/api/me", null).body()).has("storageWarning"));

        assertEquals(403, send(member, "GET", "/weather/api/storage", null).statusCode());
        assertEquals(403, send(member, "PUT", "/weather/api/storage", "{\"limitMb\":1}").statusCode());
        assertEquals(400, send(admin, "PUT", "/weather/api/storage", "{\"limitMb\":0}").statusCode());

        JsonNode low = json.readTree(send(admin, "PUT", "/weather/api/storage", "{\"limitMb\":1}").body());
        assertEquals(1, low.path("limitMb").asInt());
        assertTrue(low.path("over").asBoolean());
        JsonNode me = json.readTree(send(admin, "GET", "/weather/api/me", null).body());
        assertTrue(me.has("storageWarning"), me.toString());
        assertEquals(1, me.path("storageWarning").path("limitMb").asInt());
        assertFalse(json.readTree(send(member, "GET", "/weather/api/me", null).body()).has("storageWarning"), "only admins see the warning");
    }
}
