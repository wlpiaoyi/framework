package org.wlpiaoyi.framework.lanproxy.protocol;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/** 覆盖 IPv4、IPv6 目标往返，以及截断载荷拒绝。 */
public class ConnectTargetTest {
    /** IPv4 主机和端口编码后再解码保持不变。 */
    @Test
    public void ipv4TargetRoundTrip() {
        var original = new ConnectTarget("127.0.0.1", 18081);
        var decoded = ConnectTarget.decode(original.encode());
        assertEquals(original, decoded);
    }

    /** IPv6 主机含冒号，不能按第一个冒号拆端口。 */
    @Test
    public void ipv6TargetRoundTrip() {
        var original = new ConnectTarget("::1", 18081);
        var decoded = ConnectTarget.decode(original.encode());
        assertEquals("::1", decoded.lanHost());
        assertEquals(18081, decoded.lanPort());
    }

    /** 截断载荷必须拒绝。 */
    @Test
    public void truncatedPayloadIsRejected() {
        try {
            ConnectTarget.decode(new byte[]{0, 1});
            fail("Expected truncated CONNECT target to be rejected");
        } catch (ProxyProtocolException ignored) {
        }
    }
}
