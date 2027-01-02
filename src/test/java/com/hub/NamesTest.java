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
class NamesTest {
    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/names-" + System.nanoTime() + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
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
    void cultureAndNamesCanBeSavedListedAndRemoved() throws Exception {
        HttpClient c = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(c, "POST", "/api/auth/register", "{\"username\":\"namer\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(c, "POST", "/rune/api/worlds", "{\"name\":\"W\"}").body()).path("id").asLong();
        long lang = om.readTree(send(c, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Elven\"}").body()).path("id").asLong();
        String base = "/rune/api/languages/" + lang + "/names";

        JsonNode empty = om.readTree(send(c, "GET", base, null).body());
        assertEquals("", empty.path("culture").path("patterns").asText());
        assertEquals(0, empty.path("names").size());

        assertEquals(200, send(c, "PUT", base + "/culture", "{\"description\":\"Children get a star name at birth.\",\"patterns\":\"{given} {family}\\n{given} of {place}\"}").statusCode());
        assertEquals(200, send(c, "POST", base, "{\"name\":\"Aelar\",\"kind\":\"given\",\"gender\":\"masculine\",\"meaning\":\"star\"}").statusCode());
        assertEquals(409, send(c, "POST", base, "{\"name\":\"aelar\",\"kind\":\"given\"}").statusCode(), "same name and kind twice");
        assertEquals(400, send(c, "POST", base, "{\"name\":\"X\",\"kind\":\"banana\"}").statusCode());
        JsonNode bulk = om.readTree(send(c, "POST", base + "/bulk", "{\"text\":\"Sylva;given;feminine;leaf\\nAelar;given\\nThorn;family\\nOops;wrongkind\"}").body());
        assertEquals(2, bulk.path("added").size(), bulk.toString());
        assertEquals(1, bulk.path("onList").size());
        assertEquals(1, bulk.path("bad").size());

        JsonNode all = om.readTree(send(c, "GET", base, null).body());
        assertEquals("Children get a star name at birth.", all.path("culture").path("description").asText());
        assertEquals(3, all.path("names").size());
        long id = all.path("names").get(0).path("id").asLong();
        assertEquals(200, send(c, "PUT", "/rune/api/names/" + id, "{\"name\":\"Aelaris\",\"kind\":\"given\",\"gender\":\"any\"}").statusCode());
        assertEquals(200, send(c, "DELETE", "/rune/api/names/" + id, null).statusCode());
        assertEquals(2, om.readTree(send(c, "GET", base, null).body()).path("names").size());

        HttpClient other = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(other, "POST", "/api/auth/register", "{\"username\":\"stranger\",\"password\":\"secret-pass\"}");
        assertEquals(404, send(other, "POST", base, "{\"name\":\"Nope\"}").statusCode(), "a stranger can not even see the language");
    }

    @Test
    void namesAreFrozenByDefaultAndOnlyUnfrozenOnesFollowTheSoundChanges() throws Exception {
        HttpClient c = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        send(c, "POST", "/api/auth/register", "{\"username\":\"freezer\",\"password\":\"secret-pass\"}");
        long world = om.readTree(send(c, "POST", "/rune/api/worlds", "{\"name\":\"W\"}").body()).path("id").asLong();
        long lang = om.readTree(send(c, "POST", "/rune/api/languages", "{\"worldId\":" + world + ",\"name\":\"Elven\"}").body()).path("id").asLong();
        send(c, "POST", "/rune/api/languages/" + lang + "/edit", "{\"entity\":\"rule\",\"action\":\"CREATE\",\"payload\":{\"year\":200,\"pattern\":\"v\",\"replacement\":\"t\",\"name\":\"v to t\"}}");
        String base = "/rune/api/languages/" + lang + "/names";
        send(c, "POST", base, "{\"name\":\"Avo\",\"kind\":\"given\"}");
        send(c, "POST", base, "{\"name\":\"Uvo\",\"kind\":\"given\",\"frozen\":false,\"year\":10}");
        send(c, "POST", base, "{\"name\":\"Ovo\",\"kind\":\"given\",\"frozen\":false,\"year\":500}");

        JsonNode plain = om.readTree(send(c, "GET", base, null).body());
        for (JsonNode n : plain.path("names")) if (n.path("name").asText().equals("Avo")) assertTrue(n.path("frozen").asBoolean(), "frozen by default");

        JsonNode y300 = om.readTree(send(c, "GET", base + "?year=300", null).body());
        java.util.Map<String, JsonNode> by = new java.util.HashMap<>();
        for (JsonNode n : y300.path("names")) by.put(n.path("name").asText(), n);
        assertEquals("Avo", by.get("Avo").path("shown").asText(), "a frozen name does not change");
        assertEquals("Uto", by.get("Uvo").path("shown").asText(), "an unfrozen name follows the sound change of year 200");
        assertFalse(by.get("Ovo").path("exists").asBoolean(), "coined in 500, so not there in 300");
        JsonNode y100 = om.readTree(send(c, "GET", base + "?year=100", null).body());
        for (JsonNode n : y100.path("names")) if (n.path("name").asText().equals("Uvo")) assertEquals("Uvo", n.path("shown").asText(), "before the change");
    }
}
