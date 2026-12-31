package org.wlpiaoyi.framework.lanproxy.server;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.wlpiaoyi.framework.utils.gson.GsonBuilder;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 本机管理 HTTP。{@code GET} 返回 {@code web/} 下的登录页、管理台和静态资源；业务接口全部是 {@code POST} + JSON。
 * 登录成功后只把会话令牌放进 {@code HttpOnly} Cookie，响应体不回传该令牌。
 * 同一时刻只保留一个管理员会话；新登录会使旧会话失效。未登录业务接口返回 {@code 40100}。
 * 未登录访问 {@code /app.html}、{@code /client.html} 时重定向到登录页。静态路径拒绝 {@code ..}。未知接口包括已废弃的 {@code /config/update} 返回 {@code 40400}。
 * 登录页也要加载背景，因此 {@code /background-img-dark}、{@code /background-img-light} 不校验会话；只输出启动时确认过的对应图片。
 */
final class AdminHttpServer implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(AdminHttpServer.class);
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final String COOKIE_NAME = "token";
    /** 管理接口响应使用普通 Gson，避免仓库默认适配器把 Long 写成字符串。 */
    private static final Gson RESPONSE_JSON = new Gson();
    /** 允许输出的静态资源。其它路径一律按不存在处理，避免把 JAR 里的其它文件暴露出去。 */
    private static final Set<String> STATIC_FILES = Set.of(
            "/index.html",
            "/app.html",
            "/client.html",
            "/css/app.css",
            "/js/api.js",
            "/js/i18n.js",
            "/js/theme.js",
            "/js/ui.js",
            "/js/login.js",
            "/js/app.js",
            "/js/clients.js",
            "/js/client.js",
            "/js/mappings.js",
            "/js/metrics.js",
            "/i18n/zh-CN.json",
            "/i18n/en.json"
    );

    private final ServerConfig.AdminConfig admin;
    private final AdminService service;
    private final ServerConfig.AppearanceConfig appearance;
    private final String password;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicReference<String> sessionToken = new AtomicReference<>();
    private final SecureRandom random = new SecureRandom();
    private HttpServer server;

    AdminHttpServer(ServerConfig.AdminConfig admin, AdminService service, ServerConfig.AppearanceConfig appearance) {
        this.admin = admin;
        this.service = service;
        this.appearance = appearance;
        String value = System.getenv(admin.passwordEnv());
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("Missing password environment variable: " + admin.passwordEnv());
        }
        this.password = value;
    }

    /**
     * 绑定管理端口。默认只监听本机地址。
     *
     * @throws IOException 端口绑定失败
     */
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(admin.bindAddress(), admin.port()), 0);
        server.createContext("/", this::handle);
        server.setExecutor(executor);
        server.start();
        log.info("[lanproxy-server] admin-listen address={}:{} username={}",
                admin.bindAddress(), admin.port(), admin.username());
    }

    /**
     * 分发一次管理请求。{@code GET} 走静态页面；{@code POST} 走业务接口。
     * 业务接口先校验会话，再写出统一 JSON。
     */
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
            Map<?, ?> body = readBody(exchange);
            if ("/login".equals(path)) {
                login(exchange, body);
                return;
            }
            requireSession(exchange);
            switch (path) {
                case "/logout" -> logout(exchange);
                case "/client/list" -> writeOk(exchange, service.listClients(body));
                case "/client/detail" -> writeOk(exchange, service.clientDetail(body));
                case "/client/create" -> writeOk(exchange, service.createClient(body));
                case "/client/update" -> writeOk(exchange, service.updateClient(body));
                case "/client/delete" -> {
                    service.deleteClient(body);
                    writeOk(exchange, null);
                }
                case "/client/reissue-token" -> writeOk(exchange, service.reissueToken(body));
                case "/mapping/create" -> writeOk(exchange, service.createMapping(body));
                case "/mapping/update" -> writeOk(exchange, service.updateMapping(body));
                case "/mapping/set-enabled" -> writeOk(exchange, service.setMappingEnabled(body));
                case "/mapping/delete" -> {
                    service.deleteMapping(body);
                    writeOk(exchange, null);
                }
                case "/metrics/get" -> writeOk(exchange, service.metrics(body, false));
                case "/metrics/getandreset" -> writeOk(exchange, service.metrics(body, true));
                default -> write(exchange, 404, 40400, "not found", null, null);
            }
        } catch (AdminException e) {
            if (e.code() == 40100) {
                log.info("[lanproxy-server] admin-unauthorized path={}", path);
            } else if (e.code() == 50000) {
                log.error("[lanproxy-server] admin-failed path={} code={}", path, e.code());
            } else {
                log.info("[lanproxy-server] admin-rejected path={} code={} reason={}", path, e.code(), e.getMessage());
            }
            writeQuietly(exchange, e.httpStatus(), e.code(), e.getMessage(), null, null);
        } catch (Exception e) {
            log.error("[lanproxy-server] admin-failed path={} cause={}", path, e.getClass().getSimpleName(), e);
            writeQuietly(exchange, 500, 50000, "internal error", null, null);
        } finally {
            exchange.close();
        }
    }

    /**
     * 校验管理员用户名和密码。成功后替换当前会话，并写入 Cookie。
     * 用户名或密码错误时不区分是哪一项不对。
     */
    private void login(HttpExchange exchange, Map<?, ?> body) {
        String username = stringOrEmpty(body.get("username"));
        String given = stringOrEmpty(body.get("password"));
        if (username.isEmpty() || given.isEmpty()) {
            throw AdminException.badRequest("username and password are required");
        }
        if (!constantTimeEquals(admin.username(), username) || !constantTimeEquals(password, given)) {
            log.info("[lanproxy-server] admin-login-rejected reason=invalid-credentials");
            throw AdminException.badRequest("invalid username or password");
        }
        String token = newSessionToken();
        sessionToken.set(token);
        log.info("[lanproxy-server] admin-login-ok username={}", admin.username());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", admin.username());
        writeQuietly(exchange, 200, 20000, "success", data,
                COOKIE_NAME + "=" + token + "; Path=/; HttpOnly; SameSite=Strict");
    }

    /** 清除当前会话，并让浏览器丢掉 Cookie。 */
    private void logout(HttpExchange exchange) {
        sessionToken.set(null);
        log.info("[lanproxy-server] admin-logout username={}", admin.username());
        writeQuietly(exchange, 200, 20000, "success", null,
                COOKIE_NAME + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
    }

    /** 除登录外，业务接口都必须带上当前有效会话 Cookie。 */
    private void requireSession(HttpExchange exchange) {
        if (!hasSession(exchange)) {
            throw AdminException.unauthorized();
        }
    }

    /** @return 请求 Cookie 与当前唯一管理员会话一致时返回 {@code true} */
    private boolean hasSession(HttpExchange exchange) {
        String current = sessionToken.get();
        String cookie = readCookie(exchange);
        return current != null && cookie != null && constantTimeEquals(current, cookie);
    }

    /**
     * 输出登录页、管理台和静态资源。根路径返回登录页。
     * {@code /app.html}、{@code /client.html} 未登录时重定向到 {@code /}。路径含 {@code ..} 或不在白名单中时返回 404。
     */
    private void serveStatic(HttpExchange exchange, String rawPath) throws IOException {
        String path = normalizeStaticPath(rawPath);
        if (path == null) {
            writePlain(exchange, 404, "text/plain; charset=utf-8", "not found");
            return;
        }
        if ("/".equals(path)) {
            path = "/index.html";
        }
        if ("/background-img-dark".equals(path)) {
            serveBackground(exchange, appearance.dark());
            return;
        }
        if ("/background-img-light".equals(path)) {
            serveBackground(exchange, appearance.light());
            return;
        }
        if (("/app.html".equals(path) || "/client.html".equals(path)) && !hasSession(exchange)) {
            exchange.getResponseHeaders().set("Location", "/");
            exchange.sendResponseHeaders(302, -1);
            return;
        }
        if (!STATIC_FILES.contains(path)) {
            writePlain(exchange, 404, "text/plain; charset=utf-8", "not found");
            return;
        }
        byte[] body;
        try (InputStream in = AdminHttpServer.class.getResourceAsStream("/web" + path)) {
            if (in == null) {
                log.error("[lanproxy-server] admin-static-missing path={}", path);
                writePlain(exchange, 404, "text/plain; charset=utf-8", "not found");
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
        if (log.isDebugEnabled()) {
            log.debug("[lanproxy-server] admin-static path={} bytes={}", path, body.length);
        }
    }

    /**
     * 输出启动时确认过的背景图。文件后来被删掉，或路径已不可读时返回 404，页面回退默认底。
     */
    private void serveBackground(HttpExchange exchange, ServerConfig.BackgroundImage image) throws IOException {
        Path file = image == null ? null : image.file();
        if (file == null || !Files.isRegularFile(file)) {
            writePlain(exchange, 404, "text/plain; charset=utf-8", "not found");
            return;
        }
        long size = Files.size(file);
        if (size < 1 || size > ServerConfig.MAX_BACKGROUND_BYTES) {
            writePlain(exchange, 404, "text/plain; charset=utf-8", "not found");
            return;
        }
        byte[] body = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", image.contentType());
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /**
     * 把毛玻璃清晰度和背景开关写进页面头部，登录页和管理台首屏就能用上配置，不必等额外请求。
     */
    private byte[] injectAppearance(byte[] html) {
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
        }
        if (appearance.hasLightBackground()) {
            snippet.append("document.documentElement.setAttribute('data-background-light','on');");
        }
        snippet.append("</script>\n");
        return (text.substring(0, head) + snippet + text.substring(head)).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 规范化静态路径。解码后若出现 {@code ..}、反斜杠或空段以外的异常形式，返回 {@code null}。
     */
    private static String normalizeStaticPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) return "/";
        String decoded;
        try {
            decoded = URLDecoder.decode(rawPath, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (decoded.contains("..") || decoded.contains("\\") || decoded.contains("//")) {
            return null;
        }
        return decoded;
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (path.endsWith(".json")) return "application/json; charset=utf-8";
        return "application/octet-stream";
    }

    private void writePlain(HttpExchange exchange, int status, String contentType, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private Map<?, ?> readBody(HttpExchange exchange) throws IOException {
        byte[] raw;
        try (InputStream in = exchange.getRequestBody()) {
            raw = in.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (raw.length > MAX_BODY_BYTES) {
            throw AdminException.badRequest("request body too large");
        }
        if (raw.length == 0) return Map.of();
        try {
            Object parsed = GsonBuilder.gsonDefault().fromJson(new String(raw, StandardCharsets.UTF_8), Object.class);
            if (parsed instanceof Map<?, ?> map) return map;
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
                if (COOKIE_NAME.equals(item.substring(0, eq).trim())) {
                    return item.substring(eq + 1).trim();
                }
            }
        }
        return null;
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
        if (setCookie != null) {
            exchange.getResponseHeaders().add("Set-Cookie", setCookie);
        }
        exchange.sendResponseHeaders(httpStatus, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void writeQuietly(HttpExchange exchange, int httpStatus, int code, String message, Object data, String setCookie) {
        try {
            write(exchange, httpStatus, code, message, data, setCookie);
        } catch (IOException e) {
            log.info("[lanproxy-server] admin-write-failed cause={}", e.getClass().getSimpleName());
        }
    }

    private String newSessionToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static boolean constantTimeEquals(String left, String right) {
        byte[] a = left.getBytes(StandardCharsets.UTF_8);
        byte[] b = right.getBytes(StandardCharsets.UTF_8);
        return a.length == b.length && MessageDigest.isEqual(a, b);
    }

    private static String stringOrEmpty(Object value) {
        return value instanceof String text ? text : "";
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            log.info("[lanproxy-server] admin-listen-stopped address={}:{}", admin.bindAddress(), admin.port());
        }
        executor.shutdownNow();
        sessionToken.set(null);
    }
}
