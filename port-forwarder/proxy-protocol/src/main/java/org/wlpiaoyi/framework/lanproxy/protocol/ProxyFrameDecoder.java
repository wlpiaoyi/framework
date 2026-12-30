package org.wlpiaoyi.framework.lanproxy.protocol;

import java.util.ArrayList;
import java.util.List;

/**
 * 从 TCP/TLS 字节流中组装完整帧。
 * <p>
 * 一次 {@code feed} 可能只有半帧，也可能粘了多帧。解码器先收齐 4 字节长度，
 * 再按声明长度收齐 body；半帧留在内部缓冲，等下一次 {@code feed} 继续。
 * 每解析完一帧后复位长度状态，再消费同一次输入中的剩余字节。
 * 本类不是线程安全的，一条连接应由同一读循环独占。
 * </p>
 */
public final class ProxyFrameDecoder {
    private byte[] buffer = new byte[ProxyProtocol.LENGTH_FIELD_SIZE + ProxyProtocol.MIN_BODY_LENGTH];
    /** 当前阶段已写入 {@link #buffer} 的字节数。收长度头和收 body 时都会复用该计数。 */
    private int size;
    /** 0 表示长度头尚未收齐；非 0 表示正在按该长度收 body。 */
    private int expectedBodyLength;

    /**
     * 喂入一段新读到的字节，返回本次已经收齐的完整帧。
     *
     * @return 可能为空列表；半帧不会出现在结果中
     * @throws ProxyProtocolException 输入为空、长度非法或帧内容无法解析
     */
    public List<ProxyMessage> feed(byte[] data) {
        if (data == null) throw new ProxyProtocolException("Input bytes are missing");
        return feed(data, 0, data.length);
    }

    /**
     * 喂入 {@code data[offset, offset+length)}。
     *
     * @return 本次新组装完成的帧，按到达顺序排列
     */
    public List<ProxyMessage> feed(byte[] data, int offset, int length) {
        if (data == null) throw new ProxyProtocolException("Input bytes are missing");
        if (offset < 0 || length < 0 || offset + length > data.length) {
            throw new ProxyProtocolException("Input range is invalid");
        }
        var messages = new ArrayList<ProxyMessage>();
        int index = offset;
        int end = offset + length;
        while (index < end) {
            if (expectedBodyLength == 0) {
                // 先收齐长度头，再决定 body 要读多少，避免用半截头部计算载荷。
                int needed = ProxyProtocol.LENGTH_FIELD_SIZE - size;
                int copy = Math.min(needed, end - index);
                ensureCapacity(size + copy);
                System.arraycopy(data, index, buffer, size, copy);
                size += copy;
                index += copy;
                if (size < ProxyProtocol.LENGTH_FIELD_SIZE) break;
                expectedBodyLength = ProxyFrameCodec.readBodyLength(buffer);
                size = 0;
            }
            int needed = expectedBodyLength - size;
            int copy = Math.min(needed, end - index);
            ensureCapacity(size + copy);
            System.arraycopy(data, index, buffer, size, copy);
            size += copy;
            index += copy;
            if (size < expectedBodyLength) break;
            messages.add(ProxyFrameCodec.decodeBody(buffer, 0, expectedBodyLength));
            // 一帧处理完后复位，继续吃同一次输入里可能粘着的下一帧。
            expectedBodyLength = 0;
            size = 0;
        }
        return messages;
    }

    /** @return 是否还留有未收齐的半帧 */
    public boolean hasPendingBytes() {
        return size > 0 || expectedBodyLength > 0;
    }

    /** 丢弃半帧状态。连接关闭或协议错误后调用。 */
    public void reset() {
        size = 0;
        expectedBodyLength = 0;
    }

    private void ensureCapacity(int required) {
        if (required <= buffer.length) return;
        int capacity = buffer.length;
        while (capacity < required) {
            capacity *= 2;
        }
        byte[] grown = new byte[capacity];
        System.arraycopy(buffer, 0, grown, 0, size);
        buffer = grown;
    }
}
