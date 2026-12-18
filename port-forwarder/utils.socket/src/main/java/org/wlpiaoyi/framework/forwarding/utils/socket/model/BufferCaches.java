package org.wlpiaoyi.framework.forwarding.utils.socket.model;

import lombok.Getter;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;

import java.util.Objects;

/**
 * 缓存一个 TCP 消息帧。帧完成后只允许访问前 {@link #getFrameLength()} 字节，
 * 处理完毕后调用 {@link #reset()}，再使用同一输入中剩余的字节。
 */
public class BufferCaches {

    @Getter
    private final byte[] buffers = new byte[ForwardUtils.MAX_CACHE_SIZE];

    private int buffered;
    /** 0 表示长度字段尚未收齐。 */
    private int declaredLength;

    /**
     * 只消费输入数组的 {@code [off, len)} 中属于当前帧的字节。
     *
     * @return 未完成返回 -1；完成且输入用完返回 0；否则返回下一帧起始下标
     */
    public synchronized int loadIfNeed(byte[] bytes, int off, int len) {
        Objects.checkFromToIndex(off, len, bytes.length);
        if (off == len) return -1;
        if (declaredLength != 0 && buffered == declaredLength) {
            throw new IllegalStateException("Reset the completed frame before reading another");
        }

        if (declaredLength == 0) {
            off = copy(bytes, off, len, Integer.BYTES);
            if (buffered < Integer.BYTES) return -1;

            long length = Message.readFrameLength(buffers, 0);
            if (length < Message.headerLength() || length > buffers.length) {
                throw new IllegalArgumentException("Invalid forwarding frame length: " + length);
            }
            declaredLength = (int) length;
        }

        off = copy(bytes, off, len, declaredLength);
        return buffered == declaredLength ? (off == len ? 0 : off) : -1;
    }

    private int copy(byte[] bytes, int off, int end, int targetLength) {
        int count = Math.min(end - off, targetLength - buffered);
        System.arraycopy(bytes, off, buffers, buffered, count);
        buffered += count;
        return off + count;
    }

    /** 完整帧的有效长度；尚无完整帧时返回 0。 */
    public synchronized int getFrameLength() {
        return buffered == declaredLength ? declaredLength : 0;
    }

    public synchronized void reset() {
        buffered = 0;
        declaredLength = 0;
    }
}
