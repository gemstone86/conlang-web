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

/** Map images over 20 MB can only be uploaded by the server's admins. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BigUploadTest {

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:file:./target/test-db/bigupload-" + System.nanoTime()
                + ";MODE=PostgreSQL;NON_KEYWORDS=YEAR;DB_CLOSE_ON_EXIT=FALSE");
    }

    @LocalServerPort
    int port;

    private HttpResponse<String> post(HttpClient c, String path, byte[] body, String type) throws Exception {
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", type)
                .header("X-Eon-Request", "1").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return c.send(r, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void onlyAdminsMayUploadImagesOver20Mb() throws Exception {
        HttpClient admin = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        HttpClient member = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        post(admin, "/api/auth/register", "{\"username\":\"boss\",\"password\":\"secret-pass\"}".getBytes(), "application/json");
        post(member, "/api/auth/register", "{\"username\":\"someone\",\"password\":\"secret-pass\"}".getBytes(), "application/json");
        byte[] big = new byte[21 * 1024 * 1024], small = new byte[1024];

        HttpResponse<String> m = post(member, "/weather/api/maps?name=Big", big, "image/png");
        assertEquals(403, m.statusCode(), m.body());
        assertTrue(m.body().contains("20 MB"), m.body());
        assertEquals(400, post(member, "/weather/api/maps?name=Small", small, "image/png").statusCode(), "small but not an image: the normal error");
        // an admin passes the size check (and then fails only because the bytes are not an image)
        assertEquals(400, post(admin, "/weather/api/maps?name=Big", big, "image/png").statusCode());
    }
}
