package org.wlpiaoyi.framework.lanproxy.protocol;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 覆盖完整帧往返、拆包、粘包、超长帧、非法长度、URI 越界和未知类型。
 */
public class ProxyFrameCodecTest {

    /** 完整帧编码后再解码，字段与载荷保持一致。 */
    @Test
    public void encodeThenDecodeRoundTrip() {
        var original = new ProxyMessage(ProxyMessageType.AUTH, 7L, "office-a", "token-1".getBytes(StandardCharsets.UTF_8));
        byte[] frame = ProxyFrameCodec.encode(original);
        var decoder = new ProxyFrameDecoder();
        List<ProxyMessage> messages = decoder.feed(frame);
        assertEquals(1, messages.size());
        assertEquals(original, messages.get(0));
        assertFalse(decoder.hasPendingBytes());
        assertArrayEquals("token-1".getBytes(StandardCharsets.UTF_8), messages.get(0).payload());
    }

    /** 拆包：按单字节喂入，收齐前不得产出帧。 */
    @Test
    public void splitFrameWaitsUntilComplete() {
        var original = ProxyMessage.heartbeat(3L);
        byte[] frame = ProxyFrameCodec.encode(original);
        var decoder = new ProxyFrameDecoder();
        List<ProxyMessage> collected = new ArrayList<>();
        for (int i = 0; i < frame.length; i++) {
            collected.addAll(decoder.feed(new byte[]{frame[i]}));
            if (i < frame.length - 1) {
                assertTrue(collected.isEmpty());
                assertTrue(decoder.hasPendingBytes());
            }
        }
        assertEquals(1, collected.size());
        assertEquals(original, collected.get(0));
        assertFalse(decoder.hasPendingBytes());
    }

    /** 粘包：两帧一次喂入，必须拆成两条消息。 */
    @Test
    public void stickyFramesAreDecodedSeparately() {
        var first = new ProxyMessage(ProxyMessageType.CONNECT, 1L, "s1", new byte[]{1, 2});
        var second = new ProxyMessage(ProxyMessageType.TRANSFER, 2L, "s1", new byte[]{3, 4, 5});
        byte[] left = ProxyFrameCodec.encode(first);
        byte[] right = ProxyFrameCodec.encode(second);
        byte[] joined = new byte[left.length + right.length];
        System.arraycopy(left, 0, joined, 0, left.length);
        System.arraycopy(right, 0, joined, left.length, right.length);

        var decoder = new ProxyFrameDecoder();
        List<ProxyMessage> messages = decoder.feed(joined);
        assertEquals(2, messages.size());
        assertEquals(first, messages.get(0));
        assertEquals(second, messages.get(1));
        assertFalse(decoder.hasPendingBytes());
    }

    /** 声明长度超过 1 MiB 时拒绝。 */
    @Test
    public void oversizedDeclaredLengthIsRejected() {
        byte[] header = ByteBuffer.allocate(4).putInt(ProxyProtocol.MAX_BODY_LENGTH + 1).array();
        var decoder = new ProxyFrameDecoder();
        try {
            decoder.feed(header);
            fail("Expected oversized frame to be rejected");
        } catch (ProxyProtocolException ex) {
            assertTrue(ex.getMessage().contains("exceeds"));
        }
    }

    /** 声明长度小于最小 body 时拒绝。 */
    @Test
    public void illegalShortLengthIsRejected() {
        byte[] header = ByteBuffer.allocate(4).putInt(ProxyProtocol.MIN_BODY_LENGTH - 1).array();
        var decoder = new ProxyFrameDecoder();
        try {
            decoder.feed(header);
            fail("Expected illegal frame length to be rejected");
        } catch (ProxyProtocolException ex) {
            assertTrue(ex.getMessage().contains("Illegal frame length"));
        }
    }

    /** URI 长度越过本帧剩余字节时拒绝。 */
    @Test
    public void uriLengthBeyondBodyIsRejected() {
        ByteBuffer body = ByteBuffer.allocate(ProxyProtocol.MIN_BODY_LENGTH);
        body.put(ProxyMessageType.AUTH.code());
        body.putLong(1L);
        body.putShort((short) 8);
        try {
            ProxyFrameCodec.decodeBody(body.array());
            fail("Expected URI length overflow to be rejected");
        } catch (ProxyProtocolException ex) {
            assertTrue(ex.getMessage().contains("URI length"));
        }
    }

    /** 未知类型字节拒绝。 */
    @Test
    public void unknownTypeIsRejected() {
        ByteBuffer body = ByteBuffer.allocate(ProxyProtocol.MIN_BODY_LENGTH);
        body.put((byte) 0x09);
        body.putLong(1L);
        body.putShort((short) 0);
        try {
            ProxyFrameCodec.decodeBody(body.array());
            fail("Expected unknown type to be rejected");
        } catch (ProxyProtocolException ex) {
            assertTrue(ex.getMessage().contains("Unknown proxy message type"));
        }
    }
}
