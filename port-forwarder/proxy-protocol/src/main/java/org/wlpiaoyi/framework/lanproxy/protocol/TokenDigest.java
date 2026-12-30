package org.wlpiaoyi.framework.lanproxy.protocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 客户端 token 的 SHA-256 摘要工具。
 * 服务器 JSON 只保存十六进制摘要；校验时对收到的明文做同样摘要，再用恒定时间比较。
 * 调用方不得把明文或摘要写入日志。
 */
public final class TokenDigest {
    private TokenDigest() {}

    /**
     * @param token 明文 token
     * @return 小写十六进制 SHA-256
     */
    public static String sha256Hex(String token) {
        if (token == null) throw new IllegalArgumentException("token");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
    }

    /**
     * 判断明文 token 是否匹配已保存的摘要。
     *
     * @return 匹配返回 {@code true}；token 或摘要缺失、摘要长度不一致时返回 {@code false}
     */
    public static boolean matches(String token, String expectedHash) {
        if (token == null || expectedHash == null || expectedHash.isBlank()) return false;
        byte[] actual = sha256Hex(token).getBytes(StandardCharsets.US_ASCII);
        byte[] expected = expectedHash.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(actual, expected);
    }
}
