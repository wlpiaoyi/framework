package org.wlpiaoyi.framework.tunnel.server.web;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 管理 HTTP。页面和静态资源走 GET；业务接口全部 POST JSON。
 * 登录成功后只把会话值放进 {@code HttpOnly} Cookie。
 * 登录页也要加载背景，因此 {@code /background-img-dark}、{@code /background-img-light} 不校验会话。
 */
final class AdminHttpServer implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(AdminHttpServer.class);
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final Gson RESPONSE_JSON = new Gson();
    private static final Set<String> STATIC_FILES = Set.of(
            "/index.html",
            "/app.html",
            "/token.html",
            "/metrics.html",
            "/css/app.css",
            "/js/api.js",
            "/js/i18n.js",
            "/js/theme.js",
            "/js/ui.js",
            "/js/login.js",
            "/js/app.js",
            "/js/token.js",
            "/js/metrics.js",
            "/i18n/zh-CN.json",
            "/i18n/en.json"
    );
    private static final Set<String> LOGIN_PAGES = Set.of("/app.html", "/token.html", "/metrics.html");
    private static final Set<String> LOGIN_SCRIPTS = Set.of("/js/app.js", "/js/token.js", "/js/metrics.js");

    private final WebManagementConfig config;
    private final AdminService service;
    private final AdminSession session;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer server;

    AdminHttpServer(WebManagementConfig config, AdminService service, AdminSession session) {
        this.config = config;
        this.service = service;
        this.session = session;
    }

    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(config.bindAddress(), config.port()), 0);
        server.createContext("/", this::handle);
        server.setExecutor(executor);
        server.start();
        log.info("[fw-res] admin-listen address={}:{} username={}",
                config.bindAddress(), config.port(), config.username());
    }

    int boundPort() {
        return server == null ? config.port() : server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        try {
            if ("GET".equals(method)) {
                serveStatic(exchange, path);
                return;
            }
            if (!"POST".equals(method)) {
                write(exchange, 404, 40400, "not found", null, null);
                return;
            }
            JsonObject body = readBody(exchange);
            if ("/login".equals(path)) {
                login(exchange, body);
                return;
            }
            requireSession(exchange);
            switch (path) {
                case "/logout" -> logout(exchange);
                case "/token/list" -> writeOk(exchange, service.listTokens(body));
                case "/token/detail" -> writeOk(exchange, service.tokenDetail(body));
                case "/token/create" -> writeOk(exchange, service.createToken(body));
                case "/token/update" -> {
                    service.updateToken(body);
                    writeOk(exchange, null);
                }
                case "/token/set-enabled" -> {
                    service.setEnabled(body);
                    writeOk(exchange, null);
                }
                case "/token/reissue" -> writeOk(exchange, service.reissueToken(body));
                case "/token/delete" -> {
                    service.deleteToken(body);
                    writeOk(exchange, null);
                }
                case "/token/sessions" -> writeOk(exchange, service.sessions(body));
                case "/token/unmatched" -> writeOk(exchange, service.unmatched());
                case "/metrics/get" -> writeOk(exchange, service.metrics(body));
                case "/metrics/reset" -> writeOk(exchange, service.resetMetrics(body));
                case "/handshake/list" -> writeOk(exchange, service.handshakes(body));
                default -> write(exchange, 404, 40400, "not found", null, null);
            }
        } catch (AdminException e) {
            if (e.code() == 40100) {
                log.info("[fw-res] admin-unauthorized path={}", path);
            } else if (e.code() == 50000) {
                log.error("[fw-res] admin-failed path={} code={}", path, e.code());
            } else {
                log.info("[fw-res] admin-rejected path={} code={} reason={}", path, e.code(), e.getMessage());
            }
            writeQuietly(exchange, e.httpStatus(), e.code(), e.getMessage(), null, null);
        } catch (Exception e) {
            log.error("[fw-res] admin-failed path={} cause={}", path, e.getClass().getSimpleName(), e);
            writeQuietly(exchange, 500, 50000, "internal error", null, null);
        } finally {
            exchange.close();
        }
    }

    private void login(HttpExchange exchange, JsonObject body) {
        String username = stringField(body, "username");
        String password = stringField(body, "password");
        if (username.isEmpty() || password.isEmpty()) {
            throw AdminException.badRequest("username and password are required");
        }
        String token;
        try {
            token = session.login(username, password);
        } catch (AdminException e) {
            if (e.code() == 42900) {
                log.info("[fw-res] admin-login-rejected reason=locked");
            } else {
                log.info("[fw-res] admin-login-rejected reason=invalid-credentials");
            }
            throw e;
        }
        log.info("[fw-res] admin-login-ok username={}", config.username());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", config.username());
        writeQuietly(exchange, 200, 20000, "success", data,
                AdminSession.COOKIE_NAME + "=" + token + "; Path=/; HttpOnly; SameSite=Strict");
    }

    private void logout(HttpExchange exchange) {
        session.logout();
        log.info("[fw-res] admin-logout username={}", config.username());
        writeQuietly(exchange, 200, 20000, "success", null,
                AdminSession.COOKIE_NAME + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
    }

    private void requireSession(HttpExchange exchange) {
        session.require(readCookie(exchange));
    }

    private void serveStatic(HttpExchange exchange, String rawPath) throws IOException {
        String path = normalizeStaticPath(rawPath);
        if (path == null) {
            write(exchange, 404, 40400, "not found", null, null);
            return;
        }
        if ("/".equals(path)) path = "/index.html";
        if ("/background-img-dark".equals(path)) {
            serveBackground(exchange, config.appearance().dark());
            return;
        }
        if ("/background-img-light".equals(path)) {
            serveBackground(exchange, config.appearance().light());
            return;
        }
        boolean loggedIn = session.alive(readCookie(exchange));
        if ((LOGIN_PAGES.contains(path) || LOGIN_SCRIPTS.contains(path)) && !loggedIn) {
            exchange.getResponseHeaders().set("Location", "/");
            exchange.sendResponseHeaders(302, -1);
            return;
        }
        if (!STATIC_FILES.contains(path)) {
            write(exchange, 404, 40400, "not found", null, null);
            return;
        }
        byte[] body;
        try (InputStream in = AdminHttpServer.class.getResourceAsStream("/web" + path)) {
            if (in == null) {
                log.error("[fw-res] admin-static-missing path={}", path);
                write(exchange, 404, 40400, "not found", null, null);
                return;
            }
            body = in.readAllBytes();
        }
        if (path.endsWith(".html")) {
            body = injectAppearance(body);
        }
        exchange.getResponseHeaders().set("Content-Type", contentType(path));
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /**
     * 输出启动时读入的背景图。浏览器用版本号和 ETag 复用缓存；文件内容变化后重启进程才会换新版本。
     */
    private void serveBackground(HttpExchange exchange, AdminAppearance.BackgroundImage image) throws IOException {
        if (image == null || !image.present()) {
            write(exchange, 404, 40400, "not found", null, null);
            return;
        }
        String etag = "\"" + image.etag() + "\"";
        exchange.getResponseHeaders().set("ETag", etag);
        exchange.getResponseHeaders().set("Last-Modified", httpDate(image.lastModified()));
        exchange.getResponseHeaders().set("Cache-Control", "private, max-age=604800, immutable");
        if (etagMatches(exchange, etag)) {
            exchange.sendResponseHeaders(304, -1);
            return;
        }
        byte[] body = image.body();
        exchange.getResponseHeaders().set("Content-Type", image.contentType());
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static boolean etagMatches(HttpExchange exchange, String etag) {
        List<String> values = exchange.getRequestHeaders().get("If-None-Match");
        if (values == null) return false;
        for (String header : values) {
            for (String part : header.split(",")) {
                String item = part.trim();
                if ("*".equals(item) || etag.equals(item) || etag.equals("W/" + item) || ("W/" + etag).equals(item)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String httpDate(long epochMillis) {
        return java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
                java.time.Instant.ofEpochMilli(epochMillis).atZone(java.time.ZoneOffset.UTC));
    }

    /**
     * 把毛玻璃清晰度和背景开关写进页面头部，登录页和管理台首屏就能用上配置。
     */
    private byte[] injectAppearance(byte[] html) {
        AdminAppearance appearance = config.appearance() == null ? AdminAppearance.none() : config.appearance();
        String text = new String(html, StandardCharsets.UTF_8);
        int head = text.indexOf("</head>");
        if (head < 0) return html;
        StringBuilder snippet = new StringBuilder();
        snippet.append("<script>");
        snippet.append("document.documentElement.style.setProperty('--glass-blur','")
                .append(appearance.glassBlurPx()).append("px');");
        snippet.append("document.documentElement.style.setProperty('--backdrop-blur','")
                .append(appearance.backdropBlurPx()).append("px');");
        if (appearance.hasDarkBackground()) {
            snippet.append("document.documentElement.setAttribute('data-background-dark','on');");
            snippet.append("document.documentElement.style.setProperty('--bg-image-dark','url(\"")
                    .append(appearance.dark().versionedUrl("/background-img-dark")).append("\")');");
        }
        if (appearance.hasLightBackground()) {
            snippet.append("document.documentElement.setAttribute('data-background-light','on');");
            snippet.append("document.documentElement.style.setProperty('--bg-image-light','url(\"")
                    .append(appearance.light().versionedUrl("/background-img-light")).append("\")');");
        }
        snippet.append("</script>\n");
        return (text.substring(0, head) + snippet + text.substring(head)).getBytes(StandardCharsets.UTF_8);
    }

    private static String normalizeStaticPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) return "/";
        String decoded;
        try {
            decoded = URLDecoder.decode(rawPath, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (decoded.contains("..") || decoded.contains("\\") || decoded.contains("//")) return null;
        return decoded;
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (path.endsWith(".json")) return "application/json; charset=utf-8";
        return "application/octet-stream";
    }

    private JsonObject readBody(HttpExchange exchange) throws IOException {
        byte[] raw;
        try (InputStream in = exchange.getRequestBody()) {
            raw = in.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (raw.length > MAX_BODY_BYTES) throw AdminException.badRequest("request body too large");
        if (raw.length == 0) return new JsonObject();
        try {
            JsonElement parsed = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (parsed.isJsonObject()) return parsed.getAsJsonObject();
            throw AdminException.badRequest("request body must be a JSON object");
        } catch (JsonSyntaxException e) {
            throw AdminException.badRequest("invalid JSON");
        }
    }

    private static String readCookie(HttpExchange exchange) {
        List<String> headers = exchange.getRequestHeaders().get("Cookie");
        if (headers == null) return null;
        for (String header : headers) {
            for (String part : header.split(";")) {
                String item = part.trim();
                int eq = item.indexOf('=');
                if (eq <= 0) continue;
                if (AdminSession.COOKIE_NAME.equals(item.substring(0, eq).trim())) {
                    return item.substring(eq + 1).trim();
                }
            }
        }
        return null;
    }

    private static String stringField(JsonObject body, String key) {
        if (body == null || !body.has(key) || !body.get(key).isJsonPrimitive()
                || !body.get(key).getAsJsonPrimitive().isString()) {
            return "";
        }
        return body.get(key).getAsString();
    }

    private void writeOk(HttpExchange exchange, Object data) {
        writeQuietly(exchange, 200, 20000, "success", data, null);
    }

    private void write(HttpExchange exchange, int httpStatus, int code, String message, Object data, String setCookie)
            throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        body.put("data", data);
        byte[] bytes = RESPONSE_JSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        if (setCookie != null) exchange.getResponseHeaders().add("Set-Cookie", setCookie);
        exchange.sendResponseHeaders(httpStatus, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void writeQuietly(HttpExchange exchange, int httpStatus, int code, String message, Object data, String setCookie) {
        try {
            write(exchange, httpStatus, code, message, data, setCookie);
        } catch (IOException e) {
            log.info("[fw-res] admin-write-failed cause={}", e.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            log.info("[fw-res] admin-listen-stopped address={}:{}", config.bindAddress(), config.port());
        }
        executor.shutdownNow();
        session.clear();
    }
}
