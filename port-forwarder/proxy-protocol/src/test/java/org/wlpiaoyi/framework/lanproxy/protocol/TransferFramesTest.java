package org.wlpiaoyi.framework.lanproxy.protocol;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 覆盖 TRANSFER 单帧上限计算，以及超长读缓冲拆成多帧。 */
public class TransferFramesTest {
    /** 32 KiB 读缓冲小于单帧上限，应保持为一块。 */
    @Test
    public void readBufferFitsInOneFrame() {
        byte[] data = new byte[ProxyProtocol.READ_BUFFER_SIZE];
        List<byte[]> chunks = TransferFrames.split(data, 0, data.length, "session-1");
        assertEquals(1, chunks.size());
        assertEquals(ProxyProtocol.READ_BUFFER_SIZE, chunks.get(0).length);
        assertTrue(chunks.get(0).length <= TransferFrames.maxPayloadBytes("session-1"));
    }

    /** 超过单帧载荷上限时按顺序拆开，拼回去与原文一致。 */
    @Test
    public void oversizedReadIsSplitInOrder() {
        String uri = "session-1";
        int max = TransferFrames.maxPayloadBytes(uri);
        byte[] data = new byte[max + 10];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        List<byte[]> chunks = TransferFrames.split(data, 0, data.length, uri);
        assertEquals(2, chunks.size());
        assertEquals(max, chunks.get(0).length);
        assertEquals(10, chunks.get(1).length);
        byte[] joined = new byte[data.length];
        System.arraycopy(chunks.get(0), 0, joined, 0, chunks.get(0).length);
        System.arraycopy(chunks.get(1), 0, joined, chunks.get(0).length, chunks.get(1).length);
        assertArrayEquals(data, joined);
    }
}
