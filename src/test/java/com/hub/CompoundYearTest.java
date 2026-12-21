package com.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
class CompoundYearTest {
    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/compyear-" + System.nanoTime() + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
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
    void aCompoundIsBuiltFromTheFormsItsPartsHaveInTheGivenYear() throws Exception {
        HttpClient c = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(c, "POST", "/api/auth/register", "{\"username\":\"comp\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(c, "POST", "/rune/api/worlds", "{\"name\":\"W\"}").body()).path("id").asLong();
        long lang = om.readTree(send(c, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Elven\"}").body()).path("id").asLong();
        String e = "/rune/api/languages/" + lang + "/edit";
        long a = om.readTree(send(c, "POST", e, "{\"entity\":\"word\",\"action\":\"CREATE\",\"payload\":{\"gloss\":\"a\",\"pos\":\"noun\",\"form\":\"avo\",\"year\":10}}").body()).path("id").asLong();
        long b = om.readTree(send(c, "POST", e, "{\"entity\":\"word\",\"action\":\"CREATE\",\"payload\":{\"gloss\":\"b\",\"pos\":\"noun\",\"form\":\"c\",\"year\":10}}").body()).path("id").asLong();
        assertEquals(200, send(c, "POST", e, "{\"entity\":\"rule\",\"action\":\"CREATE\",\"payload\":{\"year\":200,\"pattern\":\"v\",\"replacement\":\"t\",\"name\":\"v to t\"}}").statusCode());
        assertEquals(200, send(c, "POST", e, "{\"entity\":\"rule\",\"action\":\"CREATE\",\"payload\":{\"year\":250,\"pattern\":\"c$\",\"replacement\":\"k\",\"name\":\"final c to k\"}}").statusCode());

        String url = "/rune/api/languages/" + lang + "/compound";
        JsonNode y100 = om.readTree(send(c, "POST", url, "{\"parts\":[" + a + "," + b + "],\"year\":100}").body());
        assertEquals("avoc", y100.path("steps").get(0).path("form").asText());
        JsonNode y300 = om.readTree(send(c, "POST", url, "{\"parts\":[" + a + "," + b + "],\"year\":300}").body());
        assertEquals("atok", y300.path("steps").get(0).path("form").asText(), y300.toString());
        assertEquals("atok", String.join("", y300.path("partForms").get(0).asText(), y300.path("partForms").get(1).asText()));
        JsonNode none = om.readTree(send(c, "POST", url, "{\"parts\":[" + a + "," + b + "]}").body());
        assertEquals("avoc", none.path("steps").get(0).path("form").asText(), "no year: the stored forms");
        assertEquals(10, none.path("earliest").asInt(), "the earliest year is when the youngest part appears");
        assertEquals(10, y300.path("earliest").asInt());
        assertEquals(400, send(c, "POST", url, "{\"parts\":[" + a + "," + b + "],\"year\":5}").statusCode(), "the parts don't exist yet in year 5");
    }
}
