package org.wlpiaoyi.framework.lanproxy.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 把一次 socket 读到的业务字节封成一帧或多帧 {@code TRANSFER}。
 * <p>
 * 技术文档第 6.1 节：单帧上限 1 MiB；一次读通常封成一帧。
 * 若这块字节超过当前 URI 下单帧可容纳的载荷，再按到达顺序拆成多帧。
 * {@code TRANSFER} 的 {@code uri} 固定为 {@code sessionId}。
 * </p>
 */
public final class TransferFrames {
    private TransferFrames() {}

    /**
     * @param uri {@code TRANSFER} 的会话号
     * @return 该 URI 下单帧最大载荷字节数
     */
    public static int maxPayloadBytes(String uri) {
        int uriBytes = uri == null ? 0 : uri.getBytes(StandardCharsets.UTF_8).length;
        int max = ProxyProtocol.MAX_BODY_LENGTH - ProxyProtocol.MIN_BODY_LENGTH - uriBytes;
        if (max < 1) {
            throw new ProxyProtocolException("TRANSFER uri leaves no room for payload");
        }
        return max;
    }

    /**
     * 按单帧上限切开业务字节，保持原顺序。
     *
     * @param data   本次读到的字节
     * @param offset 起始下标
     * @param length 有效长度
     * @param uri    {@code sessionId}
     */
    public static List<byte[]> split(byte[] data, int offset, int length, String uri) {
        if (data == null) throw new ProxyProtocolException("TRANSFER payload is missing");
        if (offset < 0 || length < 0 || offset + length > data.length) {
            throw new ProxyProtocolException("TRANSFER payload range is invalid");
        }
        int max = maxPayloadBytes(uri);
        List<byte[]> chunks = new ArrayList<>();
        int index = offset;
        int end = offset + length;
        while (index < end) {
            int size = Math.min(max, end - index);
            byte[] chunk = new byte[size];
            System.arraycopy(data, index, chunk, 0, size);
            chunks.add(chunk);
            index += size;
        }
        return chunks;
    }
}
