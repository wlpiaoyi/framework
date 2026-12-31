package org.wlpiaoyi.framework.tunnel.server.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * 管理端登录会话和失败锁定。同一时刻只保留一个会话；空闲 30 分钟失效。
 * 连续失败 5 次后锁定 5 分钟，锁定只影响登录，不影响隧道转发。
 */
final class AdminSession {
    static final String COOKIE_NAME = "fw_admin";
    private static final long IDLE_MILLIS = 30 * 60 * 1000L;
    private static final int FAIL_LIMIT = 5;
    private static final long LOCK_MILLIS = 5 * 60 * 1000L;

    private final String username;
    private final String password;
    private final SecureRandom random = new SecureRandom();
    private String sessionToken;
    private long lastAccessMillis;
    private int failures;
    private long lockUntilMillis;

    AdminSession(String username, String password) {
        this.username = username;
        this.password = password;
    }

    synchronized String login(String givenUser, String givenPassword) {
        long now = System.currentTimeMillis();
        if (now < lockUntilMillis) throw AdminException.locked();
        boolean userOk = constantTimeEquals(username, givenUser);
        boolean passOk = constantTimeEquals(password, givenPassword);
        if (!userOk || !passOk) {
            failures++;
            if (failures >= FAIL_LIMIT) {
                lockUntilMillis = now + LOCK_MILLIS;
                failures = 0;
            }
            throw AdminException.loginFailed();
        }
        failures = 0;
        lockUntilMillis = 0;
        sessionToken = newSessionToken();
        lastAccessMillis = now;
        return sessionToken;
    }

    synchronized void require(String cookie) {
        if (!valid(cookie, true)) throw AdminException.unauthorized();
    }

    synchronized boolean alive(String cookie) {
        return valid(cookie, false);
    }

    synchronized void logout() {
        sessionToken = null;
        lastAccessMillis = 0;
    }

    synchronized void clear() {
        sessionToken = null;
        lastAccessMillis = 0;
        failures = 0;
        lockUntilMillis = 0;
    }

    private boolean valid(String cookie, boolean touch) {
        if (sessionToken == null || cookie == null) return false;
        if (System.currentTimeMillis() - lastAccessMillis > IDLE_MILLIS) {
            sessionToken = null;
            return false;
        }
        if (!constantTimeEquals(sessionToken, cookie)) return false;
        if (touch) lastAccessMillis = System.currentTimeMillis();
        return true;
    }

    private String newSessionToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    static boolean constantTimeEquals(String left, String right) {
        byte[] a = left.getBytes(StandardCharsets.UTF_8);
        byte[] b = right.getBytes(StandardCharsets.UTF_8);
        return a.length == b.length && MessageDigest.isEqual(a, b);
    }
}
