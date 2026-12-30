package org.wlpiaoyi.framework.lanproxy.protocol;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 在阻塞流上读写完整应用帧。必须在 TLS 握手完成之后调用。
 * 读路径会循环直到收齐长度头和 body；写路径一次写出整帧并 flush。
 * 同一输出流若可能被多个线程写入，由调用方自行加锁。
 */
public final class ProxyFrameIO {
    private ProxyFrameIO() {}

    /**
     * 编码并写出一帧。
     *
     * @throws IOException 底层流写入失败
     */
    public static void write(OutputStream out, ProxyMessage message) throws IOException {
        out.write(ProxyFrameCodec.encode(message));
        out.flush();
    }

    /**
     * 读取下一帧。
     *
     * @return 完整消息；对端正常结束且尚未开始读长度头时返回 {@code null}
     * @throws EOFException 读到一半对端关闭
     * @throws ProxyProtocolException 长度或帧内容非法
     * @throws IOException 底层流读取失败
     */
    public static ProxyMessage read(InputStream in) throws IOException {
        byte[] header = readFully(in, ProxyProtocol.LENGTH_FIELD_SIZE, true);
        if (header == null) return null;
        int bodyLength = ProxyFrameCodec.readBodyLength(header);
        // 长度合法后才分配 body 缓冲，避免按非法超长值申请内存。
        byte[] body = readFully(in, bodyLength, false);
        return ProxyFrameCodec.decodeBody(body);
    }

    /**
     * @param allowEmptyEof 为 true 时，一开始就遇到 EOF 视为正常结束并返回 {@code null}
     */
    private static byte[] readFully(InputStream in, int length, boolean allowEmptyEof) throws IOException {
        byte[] buffer = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(buffer, offset, length - offset);
            if (read < 0) {
                if (allowEmptyEof && offset == 0) return null;
                throw new EOFException("Truncated proxy frame");
            }
            offset += read;
        }
        return buffer;
    }
}
