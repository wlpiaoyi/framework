package org.wlpiaoyi.framework.forwarding.utils.socket.model;

import org.junit.Test;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class FrameDecodingTest {
    private static final String HOST = "localhost";
    private static final int PORT = 8080;
    private static final long TOKEN = 1234567890L;
    private static final byte[] PAYLOAD = {12, 34, 56, 78};

    @Test
    public void requestTokenRoundTripsFullLongRange() {
        for (long token : new long[]{0L, TOKEN, -1L, Long.MIN_VALUE, Long.MAX_VALUE}) {
            var message = new RequestMessage(1);
            message.setToken(token);
            message.setHost(HOST);
            message.setPort(PORT);
            byte[] wire = new byte[ForwardUtils.MAX_CACHE_SIZE];
            int length = message.toBytes(wire, 0);
            var decoded = new RequestMessage(0);
            assertEquals(length, decoded.formatBytes(wire, 0, length));
            assertEquals(token, decoded.getToken());
            assertEquals(HOST, decoded.getHost());
            assertEquals(PORT, decoded.getPort());
        }
    }

    @Test
    public void requestAndResponseDecodeAtEverySplitPoint() {
        assertEverySplit(request(null), frame -> assertRequest(frame, null));
        assertEverySplit(request(PAYLOAD), frame -> assertRequest(frame, PAYLOAD));
        assertEverySplit(response(PAYLOAD), frame -> assertResponse(frame, PAYLOAD));
        assertEverySplit(response(new byte[0]), frame -> assertResponse(frame, null));
    }

    @Test
    public void onlyConsumesAvailableBytesDuringOneByteReads() {
        byte[] wire = request(PAYLOAD);
        byte[] input = new byte[8];
        Arrays.fill(input, (byte) 0x7F);
        var buffer = new BufferCaches();
        for (int i = 0; i < wire.length; i++) {
            assertEquals(-1, buffer.loadIfNeed(input, 0, 0));
            input[2] = wire[i];
            assertEquals(i + 1 == wire.length ? 0 : -1, buffer.loadIfNeed(input, 2, 3));
        }
        assertRequest(buffer, PAYLOAD);
    }

    @Test
    public void deliversCoalescedFramesInOrderAndKeepsTheNextPartialHeader() {
        byte[] first = request(PAYLOAD);
        byte[] second = request(null);
        byte[] third = request(new byte[]{23});
        byte[] input = new byte[first.length + second.length + third.length + 1];
        int startOfSecond = 1 + first.length;
        int startOfThird = startOfSecond + second.length;
        int readEnd = startOfThird + 2;
        System.arraycopy(first, 0, input, 1, first.length);
        System.arraycopy(second, 0, input, startOfSecond, second.length);
        System.arraycopy(third, 0, input, startOfThird, third.length);

        var buffer = new BufferCaches();
        assertEquals(startOfSecond, buffer.loadIfNeed(input, 1, readEnd));
        assertRequest(buffer, PAYLOAD);
        buffer.reset();
        assertEquals(0, buffer.getFrameLength());
        assertEquals(startOfThird, buffer.loadIfNeed(input, startOfSecond, readEnd));
        assertRequest(buffer, null);
        buffer.reset();
        assertEquals(-1, buffer.loadIfNeed(input, startOfThird, readEnd));
        assertEquals(0, buffer.getFrameLength());
        assertEquals(0, buffer.loadIfNeed(input, readEnd, input.length));
        assertRequest(buffer, new byte[]{23});
    }

    @Test
    public void decodesMaximumFrameInSocketSizedChunks() {
        byte[] payload = new byte[ForwardUtils.MAX_CACHE_SIZE - Message.headerLength() - Short.BYTES];
        Arrays.fill(payload, (byte) 37);
        byte[] wire = response(payload);
        assertEquals(ForwardUtils.MAX_CACHE_SIZE, wire.length);

        var buffer = new BufferCaches();
        for (int off = 0; off < wire.length; ) {
            int end = Math.min(off + ForwardUtils.BUFF_CACHE_SIZE, wire.length);
            assertEquals(end == wire.length ? 0 : -1, buffer.loadIfNeed(wire, off, end));
            off = end;
        }
        assertResponse(buffer, payload);
    }

    @Test
    public void validatesTotalLengthRegardlessOfHowThePrefixArrives() {
        for (int length : new int[]{Message.headerLength() - 1, ForwardUtils.MAX_CACHE_SIZE + 1}) {
            byte[] prefix = ByteBuffer.allocate(Integer.BYTES).putInt(length).array();
            var oneRead = new BufferCaches();
            assertThrows(IllegalArgumentException.class, () -> oneRead.loadIfNeed(prefix, 0, prefix.length));

            var split = new BufferCaches();
            assertEquals(-1, split.loadIfNeed(prefix, 0, 2));
            assertThrows(IllegalArgumentException.class, () -> split.loadIfNeed(prefix, 2, prefix.length));
            assertEquals(0, split.getFrameLength());
        }
    }

    @Test
    public void neverReadsFieldsOrPayloadPastTheValidFrameLength() {
        byte[] wire = request(PAYLOAD);
        int bodyStart = Message.headerLength();
        assertTruncatedRequest(wire, bodyStart + 1);
        assertTruncatedRequest(wire, bodyStart + Long.BYTES);
        assertTruncatedRequest(wire, bodyStart + Long.BYTES + Short.BYTES + HOST.length());
        assertTruncatedRequest(wire, wire.length - 1);

        byte[] reply = response(PAYLOAD);
        int shorterLength = reply.length - 1;
        ByteBuffer.wrap(reply).putInt(shorterLength);
        assertThrows(IllegalArgumentException.class, () -> new ResponseMessage(0).formatBytes(reply, 0, shorterLength));
    }

    @Test
    public void directParsingStillSupportsANonzeroOffsetAndUsesDeclaredLength() {
        byte[] wire = request(null);
        byte[] input = new byte[wire.length + 8];
        Arrays.fill(input, (byte) 0x7F);
        System.arraycopy(wire, 0, input, 3, wire.length);
        RequestMessage decoded = new RequestMessage(0);
        assertEquals(wire.length, decoded.formatBytes(input, 3));
        assertEquals(TOKEN, decoded.getToken());
        assertEquals(HOST, decoded.getHost());
        assertNull(decoded.getData());
    }

    private static void assertTruncatedRequest(byte[] wire, int frameLength) {
        byte[] input = wire.clone();
        ByteBuffer.wrap(input).putInt(frameLength);
        assertThrows(IllegalArgumentException.class, () -> new RequestMessage(0).formatBytes(input, 0, frameLength));
    }

    private static void assertEverySplit(byte[] wire, Consumer<BufferCaches> decode) {
        for (int split = 0; split < wire.length; split++) {
            var buffer = new BufferCaches();
            assertEquals(-1, buffer.loadIfNeed(wire, 0, split));
            assertEquals(0, buffer.getFrameLength());
            assertEquals(0, buffer.loadIfNeed(wire, split, wire.length));
            assertEquals(wire.length, buffer.getFrameLength());
            decode.accept(buffer);
        }
    }

    private static void assertRequest(BufferCaches frame, byte[] payload) {
        var message = new RequestMessage(0);
        assertEquals(frame.getFrameLength(), message.formatBytes(frame.getBuffers(), 0, frame.getFrameLength()));
        assertEquals(TOKEN, message.getToken());
        assertEquals(HOST, message.getHost());
        assertEquals(PORT, message.getPort());
        assertEquals(1, message.getId());
        assertFalse(message.checkKey());
        assertArrayEquals(payload, message.getData());
    }

    private static void assertResponse(BufferCaches frame, byte[] payload) {
        var message = new ResponseMessage(0);
        assertEquals(frame.getFrameLength(), message.formatBytes(frame.getBuffers(), 0, frame.getFrameLength()));
        assertEquals(2, message.getId());
        assertFalse(message.checkKey());
        assertArrayEquals(payload, message.getData());
    }

    private static byte[] request(byte[] payload) {
        var message = new RequestMessage(1);
        message.setToken(TOKEN);
        message.setHost(HOST);
        message.setPort(PORT);
        message.setData(payload);
        byte[] wire = new byte[ForwardUtils.MAX_CACHE_SIZE];
        return Arrays.copyOf(wire, message.toBytes(wire, 0));
    }

    private static byte[] response(byte[] payload) {
        var message = new ResponseMessage(2);
        message.setData(payload);
        byte[] wire = new byte[ForwardUtils.MAX_CACHE_SIZE];
        return Arrays.copyOf(wire, message.toBytes(wire, 0));
    }
}
