package org.wlpiaoyi.framework.tunnel.server.web;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

public class AdminHttpServerTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private AdminHttpServer server;
    private HttpClient client;
    private String base;
    private String cookie;

    @Before
    public void start() throws Exception {
        Path tokens = folder.getRoot().toPath().resolve("req-tokens.json");
        Files.writeString(tokens, """
                [{"name":"alpha","enabled":true,"token":11}]
                """);
        ForwardingRequestTokens.loadServerFile(tokens);
        Path metricsDir = folder.newFolder("metrics").toPath();
        TokenStore store = new TokenStore(tokens);
        TokenMetrics metrics = new TokenMetrics(metricsDir, store.lock());
        metrics.load();
        metrics.retain(java.util.Set.of("alpha"));
        TokenSessionRegistry registry = new TokenSessionRegistry();
        AdminService service = new AdminService(store, registry, metrics, "admin");
        AdminSession session = new AdminSession("admin", "admin");
        WebManagementConfig config = new WebManagementConfig(
                true, "127.0.0.1", 39111, "admin", "admin", metricsDir, AdminAppearance.none());
        server = new AdminHttpServer(config, service, session);
        server.start();
        client = HttpClient.newHttpClient();
        base = "http://127.0.0.1:39111";
    }

    @After
    public void stop() {
        if (server != null) server.close();
    }

    @Test
    public void loginIsRequiredAndCreateReturnsTokenString() throws Exception {
        HttpResponse<String> denied = post("/token/list", "{}", null);
        assertEquals(401, denied.statusCode());
        assertEquals(40100, json(denied).get("code").getAsInt());

        HttpResponse<String> bad = post("/login", "{\"username\":\"admin\",\"password\":\"wrong\"}", null);
        assertEquals(401, bad.statusCode());

        HttpResponse<String> login = post("/login", "{\"username\":\"admin\",\"password\":\"admin\"}", null);
        assertEquals(200, login.statusCode());
        cookie = cookie(login);
        assertNotNull(cookie);
        assertFalse(login.body().contains("fw_admin"));

        HttpResponse<String> created = post("/token/create", "{\"name\":\"beta\",\"token\":\"-1\"}", cookie);
        assertEquals(200, created.statusCode());
        JsonObject data = json(created).getAsJsonObject("data");
        assertEquals("-1", data.get("token").getAsString());
        assertTrue(ForwardingRequestTokens.authorize(-1L).accepted());

        HttpResponse<String> list = post("/token/list", "{}", cookie);
        assertFalse(list.body().contains("\"token\":"));
        assertTrue(list.body().contains("tokenMask"));
        assertTrue(json(list).getAsJsonObject("data").getAsJsonArray("items")
                .get(0).getAsJsonObject().get("upBytes").isJsonPrimitive());

        HttpResponse<String> metrics = post("/metrics/get", "{}", cookie);
        assertEquals(200, metrics.statusCode());
        assertTrue(json(metrics).getAsJsonObject("data").has("occupancy"));

        HttpResponse<String> deniedHandshake = post("/handshake/list", "{}", null);
        assertEquals(401, deniedHandshake.statusCode());
        HttpResponse<String> handshakes = post("/handshake/list", "{}", cookie);
        assertEquals(200, handshakes.statusCode());
        JsonObject handshakeData = json(handshakes).getAsJsonObject("data");
        assertTrue(handshakeData.has("occupancy"));
        assertTrue(handshakeData.getAsJsonArray("items").isEmpty());
    }

    @Test
    public void loginPageServesI18nAndFallsBackWithoutBackground() throws Exception {
        HttpResponse<String> page = get("/");
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("--glass-blur"));
        assertFalse(page.body().contains("data-background-light"));

        HttpResponse<String> i18n = get("/i18n/zh-CN.json");
        assertEquals(200, i18n.statusCode());
        assertTrue(i18n.body().contains("登录管理台"));

        HttpResponse<String> theme = get("/js/theme.js");
        assertEquals(200, theme.statusCode());

        HttpResponse<String> missing = get("/background-img-light");
        assertEquals(404, missing.statusCode());
    }

    @Test
    public void configuredBackgroundIsPublicAndInjectedIntoLoginPage() throws Exception {
        Path dir = Path.of("target/admin-bg-test");
        Files.createDirectories(dir);
        Path image = dir.resolve("light.jpg");
        Files.write(image, new byte[] {1, 2, 3, 4});
        AdminAppearance appearance = AdminAppearance.from(java.util.Map.of(
                "background-img-light", "target/admin-bg-test/light.jpg"
        ));
        assertTrue(appearance.hasLightBackground());

        server.close();
        Path tokens = folder.getRoot().toPath().resolve("req-tokens-bg.json");
        Files.writeString(tokens, """
                [{"name":"alpha","enabled":true,"token":11}]
                """);
        ForwardingRequestTokens.loadServerFile(tokens);
        Path metricsDir = folder.newFolder("metrics-bg").toPath();
        TokenStore store = new TokenStore(tokens);
        TokenMetrics metrics = new TokenMetrics(metricsDir, store.lock());
        metrics.load();
        AdminService service = new AdminService(store, new TokenSessionRegistry(), metrics, "admin");
        AdminSession session = new AdminSession("admin", "admin");
        server = new AdminHttpServer(new WebManagementConfig(
                true, "127.0.0.1", 39112, "admin", "admin", metricsDir, appearance), service, session);
        server.start();
        base = "http://127.0.0.1:39112";

        HttpResponse<String> page = get("/");
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("data-background-light"));

        HttpResponse<byte[]> background = client.send(
                HttpRequest.newBuilder(URI.create(base + "/background-img-light")).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, background.statusCode());
        assertEquals("image/jpeg", background.headers().firstValue("content-type").orElse(""));
        assertArrayEquals(new byte[] {1, 2, 3, 4}, background.body());
        String etag = background.headers().firstValue("etag").orElse("");
        assertFalse(etag.isBlank());
        assertTrue(background.headers().firstValue("cache-control").orElse("").contains("max-age=604800"));
        assertTrue(page.body().contains("/background-img-light?v=" + appearance.light().etag()));

        HttpResponse<byte[]> cached = client.send(
                HttpRequest.newBuilder(URI.create(base + "/background-img-light?v=" + appearance.light().etag()))
                        .header("If-None-Match", etag)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(304, cached.statusCode());
        Files.deleteIfExists(image);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body, String cookieHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookieHeader != null) builder.header("Cookie", cookieHeader);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String cookie(HttpResponse<String> response) {
        List<String> values = response.headers().allValues("set-cookie");
        for (String value : values) {
            if (value.startsWith("fw_admin=")) {
                return value.split(";", 2)[0];
            }
        }
        return null;
    }
}
