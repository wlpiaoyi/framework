package org.wlpiaoyi.framework.lanproxy.protocol;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 覆盖 token 摘要匹配、大小写兼容和错误 token 拒绝。 */
public class TokenDigestTest {
    /** 正确 token 能匹配摘要，十六进制大小写不影响结果。 */
    @Test
    public void matchingTokenIsAccepted() {
        String hash = TokenDigest.sha256Hex("dev-office-a-token");
        assertTrue(TokenDigest.matches("dev-office-a-token", hash));
        assertTrue(TokenDigest.matches("dev-office-a-token", hash.toUpperCase()));
    }

    /** 错误 token 或明显非法摘要必须拒绝。 */
    @Test
    public void wrongTokenIsRejected() {
        String hash = TokenDigest.sha256Hex("dev-office-a-token");
        assertFalse(TokenDigest.matches("wrong-token", hash));
        assertFalse(TokenDigest.matches("dev-office-a-token", "00"));
    }
}
