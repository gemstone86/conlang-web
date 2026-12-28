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
class TrainingYearTest {
    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/trainyear-" + System.nanoTime() + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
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
    void trainingWordsAreTheOnesThatExistInTheYearWithTheirFormThen() throws Exception {
        HttpClient c = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(c, "POST", "/api/auth/register", "{\"username\":\"trainer\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(c, "POST", "/rune/api/worlds", "{\"name\":\"W\"}").body()).path("id").asLong();
        long lang = om.readTree(send(c, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Elven\"}").body()).path("id").asLong();
        String e = "/rune/api/languages/" + lang + "/edit";
        send(c, "POST", e, "{\"entity\":\"word\",\"action\":\"CREATE\",\"payload\":{\"gloss\":\"old\",\"pos\":\"noun\",\"form\":\"avo\",\"year\":10}}");
        send(c, "POST", e, "{\"entity\":\"word\",\"action\":\"CREATE\",\"payload\":{\"gloss\":\"young\",\"pos\":\"noun\",\"form\":\"bivo\",\"year\":500}}");
        assertEquals(200, send(c, "POST", e, "{\"entity\":\"rule\",\"action\":\"CREATE\",\"payload\":{\"year\":200,\"pattern\":\"v\",\"replacement\":\"t\",\"name\":\"v to t\"}}").statusCode());

        String url = "/rune/api/languages/" + lang + "/train?n=10&year=";
        JsonNode y100 = om.readTree(send(c, "GET", url + "100", null).body());
        assertEquals(1, y100.path("words").size(), y100.toString());
        assertEquals("avo", y100.path("words").get(0).path("form").asText());
        JsonNode y300 = om.readTree(send(c, "GET", url + "300", null).body());
        assertEquals("ato", y300.path("words").get(0).path("form").asText(), "the sound change from 200 applies");
        JsonNode y600 = om.readTree(send(c, "GET", url + "600", null).body());
        assertEquals(2, y600.path("words").size(), "the younger word exists by 600");
        JsonNode y5 = om.readTree(send(c, "GET", url + "5", null).body());
        assertEquals(0, y5.path("words").size(), "nothing exists in year 5");
        JsonNode now = om.readTree(send(c, "GET", "/rune/api/languages/" + lang + "/train?n=1", null).body());
        assertEquals(1, now.path("words").size(), "no year: the language as it is now, limited by n");
    }
}
