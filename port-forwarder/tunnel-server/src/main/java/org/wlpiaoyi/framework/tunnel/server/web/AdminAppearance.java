package org.wlpiaoyi.framework.tunnel.server.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * 管理台外观。深浅色背景图和毛玻璃清晰度从 {@code response.json} 顶层读取。
 * 某一主题的路径写了但文件不存在时，该主题回退默认云母底，不阻止启动。
 */
public record AdminAppearance(
        BackgroundImage dark,
        BackgroundImage light,
        int glassClarity
) {
    static final int DEFAULT_GLASS_CLARITY = 42;
    static final long MAX_BACKGROUND_BYTES = 16L * 1024 * 1024;

    public record BackgroundImage(
            String configuredPath,
            Path file,
            String contentType,
            String etag,
            long lastModified,
            byte[] body
    ) {
        public boolean present() {
            return file != null && body != null && etag != null;
        }

        /** 页面用带版本号的地址引用背景图，文件内容变化后浏览器会重新下载。 */
        public String versionedUrl(String path) {
            return path + "?v=" + etag;
        }
    }

    public static AdminAppearance none() {
        return new AdminAppearance(null, null, DEFAULT_GLASS_CLARITY);
    }

    public static AdminAppearance from(Map<?, ?> root) throws IOException {
        int glassClarity = optionalRange(root.get("glass-clarity"), DEFAULT_GLASS_CLARITY, 0, 100, "glass-clarity");
        return new AdminAppearance(
                loadBackground(root, "background-img-dark"),
                loadBackground(root, "background-img-light"),
                glassClarity
        );
    }

    public boolean hasDarkBackground() {
        return dark != null && dark.present();
    }

    public boolean hasLightBackground() {
        return light != null && light.present();
    }

    /** 把清晰度映射成 CSS 模糊像素。42 对应默认 28px。 */
    public int glassBlurPx() {
        return Math.round((100 - glassClarity) * 28f / 58f);
    }

    public int backdropBlurPx() {
        return Math.round(glassBlurPx() * 18f / 28f);
    }

    private static BackgroundImage loadBackground(Map<?, ?> root, String key) throws IOException {
        String configured = optionalString(root, key);
        if (configured == null) return null;
        Path resolved = resolveInsideWorkingDirectory(configured, key);
        if (!Files.isRegularFile(resolved)) {
            return new BackgroundImage(configured, null, null, null, 0L, null);
        }
        String contentType = imageContentType(resolved);
        if (contentType == null) {
            throw new IOException(key + " must be a jpg, jpeg, png, webp, or gif file: " + configured);
        }
        long size = Files.size(resolved);
        if (size < 1 || size > MAX_BACKGROUND_BYTES) {
            throw new IOException(key + " must be between 1 byte and 16 MiB: " + configured);
        }
        byte[] body = Files.readAllBytes(resolved);
        return new BackgroundImage(
                configured,
                resolved,
                contentType,
                sha256(body),
                Files.getLastModifiedTime(resolved).toMillis(),
                body
        );
    }

    static Path resolveInsideWorkingDirectory(String configured, String key) throws IOException {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path candidate = Path.of(configured);
        Path resolved = (candidate.isAbsolute() ? candidate : cwd.resolve(candidate)).toAbsolutePath().normalize();
        if (!isInside(cwd, resolved)) {
            throw new IOException(key + " must stay inside the process working directory: " + configured);
        }
        return resolved;
    }

    static boolean isInside(Path root, Path child) {
        Path base = root.toAbsolutePath().normalize();
        Path target = child.toAbsolutePath().normalize();
        if (target.startsWith(base)) return true;
        String baseText = base.toString();
        String targetText = target.toString();
        if (targetText.length() < baseText.length()) return false;
        if (!targetText.regionMatches(true, 0, baseText, 0, baseText.length())) return false;
        if (targetText.length() == baseText.length()) return true;
        char next = targetText.charAt(baseText.length());
        return next == '/' || next == '\\';
    }

    static String imageContentType(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".gif")) return "image/gif";
        return null;
    }

    private static String optionalString(Map<?, ?> root, String key) throws IOException {
        Object value = root.get(key);
        if (value == null) return null;
        if (value instanceof String text) return text.isBlank() ? null : text.trim();
        throw new IOException("Expected string field: " + key);
    }

    private static String sha256(byte[] body) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is required to cache background images", e);
        }
    }

    private static int optionalRange(Object value, int defaultValue, int min, int max, String key) throws IOException {
        if (value == null) return defaultValue;
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw)) {
                int parsed = (int) raw;
                if (parsed >= min && parsed <= max) return parsed;
            }
        }
        throw new IOException("Expected integer " + min + "-" + max + " in " + key);
    }
}
