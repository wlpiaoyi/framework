package org.wlpiaoyi.framework.tunnel.server.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens.ServerToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 管理端维护的令牌名单。先写回 {@code req-tokens.json}，成功后再替换内存校验表。
 * 写文件失败时内存表保持变更前状态。
 */
final class TokenStore {
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Path file;
    private final SecureRandom random = new SecureRandom();
    private final Object lock = new Object();

    TokenStore(Path file) {
        this.file = file;
    }

    Object lock() {
        return lock;
    }

    List<ServerToken> snapshot() {
        return ForwardingRequestTokens.serverTokens();
    }

    Optional<ServerToken> find(String name) {
        for (ServerToken token : snapshot()) {
            if (token.name().equals(name)) return Optional.of(token);
        }
        return Optional.empty();
    }

    ServerToken require(String name) {
        return find(name).orElseThrow(() -> AdminException.notFound("token name not found"));
    }

    ServerToken create(String name, boolean enabled, Long token) throws IOException {
        synchronized (lock) {
            List<ServerToken> next = new ArrayList<>(snapshot());
            long value = token == null ? uniqueRandom(next) : token;
            next.add(new ServerToken(name, enabled, value));
            persistAndReplace(next);
            return new ServerToken(name, enabled, value);
        }
    }

    void rename(String name, String newName) throws IOException {
        synchronized (lock) {
            List<ServerToken> next = new ArrayList<>();
            boolean found = false;
            for (ServerToken item : snapshot()) {
                if (item.name().equals(name)) {
                    next.add(new ServerToken(newName, item.enabled(), item.token()));
                    found = true;
                } else {
                    next.add(item);
                }
            }
            if (!found) throw AdminException.notFound("token name not found");
            persistAndReplace(next);
        }
    }

    ServerToken setEnabled(String name, boolean enabled) throws IOException {
        synchronized (lock) {
            List<ServerToken> next = new ArrayList<>();
            ServerToken updated = null;
            for (ServerToken item : snapshot()) {
                if (item.name().equals(name)) {
                    updated = new ServerToken(name, enabled, item.token());
                    next.add(updated);
                } else {
                    next.add(item);
                }
            }
            if (updated == null) throw AdminException.notFound("token name not found");
            persistAndReplace(next);
            return updated;
        }
    }

    ServerToken reissue(String name, Long token) throws IOException {
        synchronized (lock) {
            List<ServerToken> current = snapshot();
            List<ServerToken> next = new ArrayList<>();
            ServerToken updated = null;
            for (ServerToken item : current) {
                if (item.name().equals(name)) {
                    long value = token == null ? uniqueRandom(current) : token;
                    updated = new ServerToken(name, item.enabled(), value);
                    next.add(updated);
                } else {
                    next.add(item);
                }
            }
            if (updated == null) throw AdminException.notFound("token name not found");
            persistAndReplace(next);
            return updated;
        }
    }

    ServerToken delete(String name) throws IOException {
        synchronized (lock) {
            List<ServerToken> next = new ArrayList<>();
            ServerToken removed = null;
            for (ServerToken item : snapshot()) {
                if (item.name().equals(name)) removed = item;
                else next.add(item);
            }
            if (removed == null) throw AdminException.notFound("token name not found");
            persistAndReplace(next);
            return removed;
        }
    }

    static String mask(long token) {
        String text = Long.toString(token);
        boolean negative = text.startsWith("-");
        String digits = negative ? text.substring(1) : text;
        if (digits.length() <= 4) return "*".repeat(Math.max(digits.length(), 1));
        return "*".repeat(digits.length() - 4) + digits.substring(digits.length() - 4);
    }

    private void persistAndReplace(List<ServerToken> next) throws IOException {
        try {
            ForwardingRequestTokens.validateServerTokens(next);
        } catch (IOException e) {
            throw AdminException.badRequest(readable(e.getMessage()));
        }
        writeFile(next);
        try {
            ForwardingRequestTokens.replaceServerTokens(next);
        } catch (IOException e) {
            throw new IOException("Token file was written but in-memory table was not replaced", e);
        }
    }

    private void writeFile(List<ServerToken> tokens) throws IOException {
        JsonArray array = new JsonArray();
        for (ServerToken token : tokens) {
            JsonObject item = new JsonObject();
            item.addProperty("name", token.name());
            item.addProperty("enabled", token.enabled());
            item.addProperty("token", token.token());
            array.add(item);
        }
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, PRETTY.toJson(array) + System.lineSeparator(), StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private long uniqueRandom(List<ServerToken> current) {
        for (int i = 0; i < 32; i++) {
            long value = random.nextLong();
            boolean used = false;
            for (ServerToken token : current) {
                if (token.token() == value) {
                    used = true;
                    break;
                }
            }
            if (!used) return value;
        }
        throw AdminException.serverError("cannot generate a unique token");
    }

    private static String readable(String message) {
        if (message == null) return "invalid token list";
        if (message.contains("Duplicate req-tokens name")) return "token name already exists";
        if (message.contains("Duplicate req-tokens token")) return "token already exists";
        if (message.contains("at least one token")) return "at least one token must stay enabled";
        if (message.contains("1-64")) return "name must be 1-64 characters";
        return message;
    }
}
