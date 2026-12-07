package com.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CriticChecksTest {

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/critic-" + System.nanoTime()
                + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
    }

    @LocalServerPort
    int port;

    private HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    }

    private HttpResponse<String> get(HttpClient c, String path) throws Exception {
        return c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient c, String path, String json, boolean eonHeader) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json));
        if (eonHeader) b.header("X-Eon-Request", "1");
        return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private final ObjectMapper om = new ObjectMapper();

    private long lang(HttpClient c, long world, String name, Long parent, Integer split) throws Exception {
        String body = "{\"worldId\":" + world + ",\"name\":\"" + name + "\"" + (parent == null ? "" : ",\"parentId\":" + parent + ",\"splitYear\":" + split) + "}";
        return om.readTree(post(c, "/rune/api/languages", body, false).body()).path("id").asLong();
    }

    private HttpResponse<String> edit(HttpClient c, long lang, String entity, String action, Long id, String payload) throws Exception {
        return post(c, "/rune/api/languages/" + lang + "/edit", "{\"entity\":\"" + entity + "\",\"action\":\"" + action + "\""
                + (id == null ? "" : ",\"entityId\":" + id) + ",\"payload\":" + payload + "}", false);
    }

    private JsonNode json(HttpResponse<String> r) throws Exception {
        assertEquals(200, r.statusCode(), r.body());
        return om.readTree(r.body());
    }

    /** The built word: {surface, gloss, parts}. */
    private JsonNode built(HttpClient c, long lang, String source, int year) throws Exception {
        return json(post(c, "/rune/api/languages/" + lang + "/sentences/build", "{\"source\":\"" + source + "\",\"year\":" + year + "}", false)).path("words").get(0);
    }

    private void rule(HttpClient c, long lang, String grp, String label, String affix, Integer year) throws Exception {
        HttpResponse<String> r = edit(c, lang, "formrule", "CREATE", null, "{\"grp\":\"" + grp + "\",\"label\":\"" + label + "\",\"pos\":\"noun\",\"placement\":\"suffix\",\"affix\":\""
                + affix + "\"" + (year == null ? "" : ",\"year\":" + year) + "}");
        assertEquals(200, r.statusCode(), r.body());
    }

    @Test
    void checksAndCloseLabels() throws Exception {
        HttpClient owner = client();
        post(owner, "/api/auth/register", "{\"username\":\"critic\",\"password\":\"secret-pass\"}", false);
        long world = om.readTree(post(owner, "/rune/api/worlds", "{\"name\":\"Ygg\"}", false).body()).path("id").asLong();
        long elven = lang(owner, world, "Elven", null, null);
        assertEquals(200, edit(owner, elven, "word", "CREATE", null, "{\"gloss\":\"stone\",\"pos\":\"noun\",\"form\":\"tal\",\"year\":10}").statusCode());
        assertEquals(200, edit(owner, elven, "word", "CREATE", null, "{\"gloss\":\"plural\",\"pos\":\"noun\",\"form\":\"ni\",\"year\":10}").statusCode());
        assertEquals(200, edit(owner, elven, "word", "CREATE", null, "{\"gloss\":\"(plural)\",\"pos\":\"noun\",\"form\":\"ni\",\"year\":10}").statusCode());
        assertEquals(200, edit(owner, elven, "word", "CREATE", null, "{\"gloss\":\"water\",\"pos\":\"noun\",\"form\":\"ko\",\"year\":10}").statusCode());
        assertEquals(200, edit(owner, elven, "word", "CREATE", null, "{\"gloss\":\"fire\",\"pos\":\"noun\",\"form\":\"ko\",\"year\":10}").statusCode());
        assertEquals(200, edit(owner, elven, "rule", "CREATE", null, "{\"pattern\":\"m\",\"replacement\":\"n\",\"year\":500}").statusCode());
        assertEquals(200, edit(owner, elven, "rule", "CREATE", null, "{\"pattern\":\"t\",\"replacement\":\"d\",\"year\":-3000}").statusCode());
        assertEquals(200, edit(owner, elven, "rule", "CREATE", null, "{\"pattern\":\"[aeiouyöä]l\",\"replacement\":\"x\",\"year\":600}").statusCode());
        assertEquals(200, edit(owner, elven, "formrule", "CREATE", null, "{\"grp\":\"tense\",\"label\":\"Past (perfect)\",\"pos\":\"noun\",\"placement\":\"suffix\",\"affix\":\"ra\"}").statusCode());

        JsonNode check = json(get(owner, "/rune/api/languages/" + elven + "/check"));
        java.util.Map<String, JsonNode> by = new java.util.HashMap<>();
        for (JsonNode c : check.path("checks")) by.put(c.path("key").asText(), c);
        String unused = by.get("unused").toString();
        assertTrue(unused.contains("Why:") && unused.contains("No word has 'm'"), unused);
        assertTrue(unused.contains("No word exists in Elven before year -3000"), unused);
        assertEquals(1, by.get("duplicates").path("count").asInt(), by.get("duplicates").toString());
        assertEquals(1, by.get("homophones").path("count").asInt(), by.get("homophones").toString());   // water / fire, not plural / (plural)
        assertTrue(by.get("sounds").toString().contains("autoSounds"), by.get("sounds").toString());

        // "past-per" reads as "Past (perfect)", and a wrong name says what it could be
        JsonNode w = built(owner, elven, "(stone-past-per)", 100);
        assertTrue(w.toString().contains("talra"), w.toString());
        assertTrue(w.toString().contains("used 'Past (perfect)' for 'past-per'"), w.toString());
        JsonNode bad = built(owner, elven, "(stone-pasture)", 100);
        assertFalse(bad.toString().contains("talra"), bad.toString());
    }
}
