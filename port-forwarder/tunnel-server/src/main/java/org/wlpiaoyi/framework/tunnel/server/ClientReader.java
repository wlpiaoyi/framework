package org.wlpiaoyi.framework.tunnel.server;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardUtils;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.ResponseMessage;
import org.wlpiaoyi.framework.tunnel.server.web.TokenRuntime;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.IWriter;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;

import java.util.Arrays;

/**
 * response 侧用于读取真实目标服务器响应数据的处理器。
 * <p>
 * 每个到目标的出站连接都由单独的读任务调用一个 {@code ClientReader} 实例。
 * 职责：
 * <ul>
 *   <li>读取目标服务器返回的原始字节。</li>
 *   <li>仅按 legacy-v1 加密载荷，并封装为 {@link ResponseMessage}。</li>
 *   <li>通过 {@link #serverWriter} 将帧写回 request 模块。</li>
 *   <li>目标连接结束后，由传输层关闭整个会话。</li>
 * </ul>
 * </p>
 */
@Slf4j
public class ClientReader implements IReader {

    /** 隧道回程 writer；同一会话下的多个目标读任务可能共享它。 */
    private final IWriter serverWriter;
    private final ForwardingWireProtocol wireProtocol;
    private final TokenRuntime runtime;
    /** 隧道会话标识。本 reader 回调里的 clientId 是出站目标连接，不能拿来累计会话流量。 */
    private final int tunnelClientId;

    /** 消息序号计数器 */
    private int messageId = 0;

    /** 复用的字节缓存，用于序列化 ResponseMessage */
    private final byte[] bufferCaches = new byte[ForwardUtils.MAX_CACHE_SIZE];

    public ClientReader(IWriter serverWriter, ForwardingWireProtocol wireProtocol) {
        this(serverWriter, wireProtocol, TokenRuntime.DISABLED, -1);
    }

    public ClientReader(IWriter serverWriter, ForwardingWireProtocol wireProtocol,
                        TokenRuntime runtime, int tunnelClientId) {
        this.serverWriter = serverWriter;
        this.wireProtocol = wireProtocol;
        this.runtime = runtime == null ? TokenRuntime.DISABLED : runtime;
        this.tunnelClientId = tunnelClientId;
    }

    /**
     * 目标连接建立时的回调。
     *
     * @param clientId 连接唯一标识
     * @param host     目标对端地址
     * @param port     目标对端端口
     * @return 固定返回 1
     */
    @Override
    public int begin(int clientId, String host, int port) {
        log.info("[fw-res] target-socket-ready clientId={} targetPeer={}:{}", clientId, host, port);
        this.runtime.setTarget(this.tunnelClientId, host + ":" + port);
        return 1;
    }

    /**
     * 收到目标服务器响应数据时的回调。
     * <p>
     * 按协议封装为 {@link ResponseMessage}，通过 {@link #serverWriter} 写回 request。
     * 同一目标连接由一个读任务按顺序处理；多个目标共享隧道时，由 writer 保证每帧连续写入。
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param readBytes 读取到的字节数组
     * @param readLen   本次读取有效长度
     * @return 固定返回 0
     */
    @Override
    public int read(int clientId, byte[] readBytes, int readLen) {
        this.messageId++;
        if (this.messageId < 0) this.messageId = 1;

        ResponseMessage message = new ResponseMessage(this.messageId);
        // 读任务会复用 readBytes，只复制本次读取到的字节作为帧载荷。
        byte[] data = Arrays.copyOf(readBytes, readLen);
        message.setData(wireProtocol == ForwardingWireProtocol.TLS_V2
                ? data : SecurityUtils.getSecurity().encrypt(data, 0, data.length));
        if (message.checkKey()) throw new RuntimeException("message check error！clientId:" + clientId);

        // 在 Hub 上序列化，并经同一条隧道写回 request。
        message.toBytes(this.bufferCaches, 0);
        this.serverWriter.write(clientId, this.bufferCaches, message.getLen());
        this.runtime.addDown(this.tunnelClientId, readLen);

        if (log.isDebugEnabled()) {
            log.debug("[fw-res] target->request clientId={} msgId={} protocol={} frameLen={} dataLen={} payloadLen={}",
                    clientId, message.getId(), wireProtocol, message.getLen(), readLen, message.getData().length);
        }
        return 0;
    }

    /**
     * 目标连接发生异常时的回调。
     *
     * @param clientId 连接唯一标识
     * @param e        异常对象
     */
    @Override
    public void error(int clientId, Exception e) {
        if (SocketQuietErrors.isBenignClose(e)) {
            log.debug("[fw-res] target-read-closed clientId={} ({})", clientId, e.toString());
        } else {
            log.error("[fw-res] target-read-error clientId={}", clientId, e);
        }
    }

    /**
     * 目标读任务结束时的回调。
     * <p>
     * 回调结束后，传输层关闭与 request 的 Hub 连接，通知 request 侧结束转发。
     * </p>
     *
     * @param clientId 连接唯一标识
     */
    @Override
    public void end(int clientId) {
        log.info("[fw-res] target-read-end clientId={}", clientId);
    }
}
