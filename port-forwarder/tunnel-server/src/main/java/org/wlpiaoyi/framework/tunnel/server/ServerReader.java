package org.wlpiaoyi.framework.tunnel.server;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingRequestTokens;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingTransport;
import org.wlpiaoyi.framework.forwarding.utils.socket.ForwardingWireProtocol;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.BufferCaches;
import org.wlpiaoyi.framework.forwarding.utils.socket.model.RequestMessage;
import org.wlpiaoyi.framework.tunnel.server.web.TokenRuntime;
import org.wlpiaoyi.framework.utils.socket.IReader;
import org.wlpiaoyi.framework.utils.socket.SocketQuietErrors;
import org.wlpiaoyi.framework.utils.socket.IWriter;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Hub（response）侧用于读取 request 隧道数据的处理器。
 * <p>
 * 每个来自 request 的新连接都会创建一个 {@code ServerReader} 实例。
 * 核心职责：
 * <ul>
 *   <li><b>粘包处理</b>：使用 {@link BufferCaches} 组装完整帧。</li>
 *   <li><b>解析请求</b>：从 {@link RequestMessage} 提取目标地址和载荷。</li>
 *   <li><b>转发</b>：仅按 legacy-v1 解密载荷，再发送给目标。</li>
 *   <li>按目标地址缓存连接，socket 由 {@link ForwardingTransport.Session} 统一关闭。</li>
 * </ul>
 * </p>
 */
@Slf4j
public class ServerReader implements IReader {

    private final ForwardingTransport.Session session;
    private final ForwardingWireProtocol wireProtocol;
    private final TokenRuntime runtime;

    /** 写回 request 的隧道通道，由监听器创建此 reader 时传入。 */
    private final IWriter tunnelWriter;

    /** 仅由本会话的入站读任务访问。 */
    private final Map<String, IWriter> targetWriters = new HashMap<>();

    /** 消息序号计数器 */
    private int messageId = 0;

    /** 本会话第一帧通过后记住的令牌；后续帧必须保持一致。 */
    private Long acceptedToken;

    /** 本会话已匹配到的客户端名称，只用于日志。 */
    private String acceptedName;

    /** 粘包/拆包缓冲区 */
    private final BufferCaches bufferCaches = new BufferCaches();

    public ServerReader(ForwardingTransport.Session session, ForwardingWireProtocol wireProtocol, IWriter tunnelWriter) {
        this(session, wireProtocol, tunnelWriter, TokenRuntime.DISABLED);
    }

    public ServerReader(ForwardingTransport.Session session, ForwardingWireProtocol wireProtocol,
                        IWriter tunnelWriter, TokenRuntime runtime) {
        this.session = session;
        this.wireProtocol = wireProtocol;
        this.tunnelWriter = tunnelWriter;
        this.runtime = runtime == null ? TokenRuntime.DISABLED : runtime;
    }

    /**
     * Hub 接收新的 request 连接时的回调；如果启用了 mTLS，此时握手及协议校验已经通过。
     *
     * @param clientId 连接唯一标识
     * @param host     对端地址
     * @param port     对端端口
     * @return 固定返回 1
     */
    @Override
    public int begin(int clientId, String host, int port) {
        log.info("[fw-res] peer-open clientId={} peer={}:{}", clientId, host, port);
        this.runtime.begin(clientId, host + ":" + port);
        return 1;
    }

    /**
     * 收到 request 隧道数据时的回调。
     * <p>
     * 循环调用 {@link #read(int, byte[], int, int)} 处理所有完整帧，解决 TCP 粘包问题。
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param readBytes 读取到的字节数组
     * @param readLen   本次读取有效长度
     * @return 当前输入处理完或还需更多数据时返回 0；目标建连失败返回 -1 结束会话
     */
    @Override
    public int read(int clientId, byte[] readBytes, int readLen) {
        if (readLen == 0) return 0;
        int off = this.read(clientId, readBytes, 0, readLen);
        while (off > 0) {
            off = this.read(clientId, readBytes, off, readLen);
        }
        return off;
    }

    /**
     * Hub 连接发生异常时的回调。
     * <p>
     * 此回调区分正常关闭与异常错误并记录日志；目标连接由会话统一回收。
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param e        异常对象
     */
    @Override
    public void error(int clientId, Exception e) {
        if (SocketQuietErrors.isBenignClose(e)) {
            log.debug("[fw-res] peer-tcp-end clientId={} ({})", clientId, e.toString());
        } else {
            log.error("[fw-res] peer-error clientId={}", clientId, e);
        }
    }

    /**
     * 隧道读任务结束时的回调。
     * <p>
     * 此回调只记日志；回调返回后，传输层关闭本会话的目标连接。
     * </p>
     *
     * @param clientId 连接唯一标识
     */
    @Override
    public void end(int clientId) {
        this.runtime.end(clientId);
        log.info("[fw-res] peer-close clientId={}", clientId);
    }

    /** 同一会话内复用同一目标的连接；不同会话不共享 writer 或目标 socket。 */
    private IWriter getTargetWriter(int clientId, String host, int port) {
        String key = host + ":" + port;
        IWriter targetWriter = targetWriters.get(key);
        if (targetWriter != null) return targetWriter;
        try {
            targetWriter = session.connect(host, port, new ClientReader(tunnelWriter, wireProtocol, runtime, clientId));
            targetWriters.put(key, targetWriter);
            this.runtime.setTarget(clientId, key);
            log.info("[fw-res] target-channel-open clientId={} target={}:{}", clientId, host, port);
            return targetWriter;
        } catch (IOException e) {
            log.error("[fw-res] target-connect-fail clientId={} target={}:{}", clientId, host, port, e);
            return null;
        }
    }

    /**
     * 处理单帧 RequestMessage 的核心方法。
     * <p>
     * 执行流程：
     * <ol>
     *   <li>通过 {@link BufferCaches#loadIfNeed} 组装完整帧。</li>
     *   <li>解析 {@link RequestMessage}，校验消息合法性。</li>
     *   <li>获取或创建到目标服务器的连接；有载荷则按协议转发。</li>
     * </ol>
     * </p>
     *
     * @param clientId 连接唯一标识
     * @param bytes    字节数组
     * @param off      本次处理起始偏移
     * @param len      本次读取的结束下标（不包含）
     * @return 有剩余输入时返回下一帧下标；输入已消费或帧不完整返回 0；建连失败返回 -1
     */
    private int read(int clientId, byte[] bytes, int off, int len) {
        int cOff = -1;
        try {
            this.messageId++;
            if (this.messageId < 0) this.messageId = 1;
            // 粘包处理
            cOff = this.bufferCaches.loadIfNeed(bytes, off, len);
            if (cOff == -1) {
                if (log.isDebugEnabled()) {
                    log.debug("[fw-res] request frame-incomplete clientId={} chunkBytes={}", clientId, len - off);
                }
                return 0;
            }

            // 解析器只能读取当前帧的有效范围，不读取缓冲区中残留的上一帧数据。
            int frameLength = this.bufferCaches.getFrameLength();
            RequestMessage message = new RequestMessage(this.messageId);
            try {
                message.formatBytes(this.bufferCaches.getBuffers(), 0, frameLength);
            } catch (IllegalArgumentException e) {
                // 旧帧、截断帧或读不出合法令牌字段时，拒绝该客户端后续全部请求。
                log.info("[fw-res] token-rejected clientId={} reason=missing", clientId);
                this.runtime.reject(clientId, null, "missing");
                return -1;
            }
            if (message.checkKey()) throw new RuntimeException("message check error！clientId:" + clientId);
            if (!acceptToken(clientId, message.getToken())) return -1;

            byte[] payload = message.getData();
            if (log.isDebugEnabled()) {
                log.debug("[fw-res] request-parsed clientId={} msgId={} protocol={} frameLen={} payloadLen={}",
                        clientId, message.getId(), wireProtocol, frameLength, payload == null ? 0 : payload.length);
            }

            // 即使没有载荷也要建立目标连接：空首帧允许由目标先发送业务数据。
            IWriter targetWriter = this.getTargetWriter(clientId, message.getHost(), message.getPort());
            if (targetWriter == null) return -1;

            if (payload != null && payload.length > 0) {
                var data = wireProtocol == ForwardingWireProtocol.TLS_V2
                        ? payload : SecurityUtils.getSecurity().decrypt(payload, 0, payload.length);
                targetWriter.write(clientId, data, data.length);
                this.runtime.addUp(clientId, this.acceptedName, data.length);
                if (log.isDebugEnabled()) {
                    log.debug("[fw-res] request->target clientId={} msgId={} dataLen={}",
                            clientId, message.getId(), data.length);
                }
            }
            return cOff;
        } finally {
            // 只在收齐一帧后重置；半帧保留到下一次 TCP/TLS 读取。
            if (cOff != -1) this.bufferCaches.reset();
        }
    }

    /**
     * 每帧都校验令牌。缺失、未登记、停用或中途换令牌时返回 false，调用方结束会话。
     */
    private boolean acceptToken(int clientId, long token) {
        var decision = ForwardingRequestTokens.authorize(token);
        if (!decision.accepted()) {
            log.info("[fw-res] token-rejected clientId={} name={} reason={}",
                    clientId, decision.name() == null ? "-" : decision.name(), decision.reason());
            this.runtime.reject(clientId, decision.name(), decision.reason());
            return false;
        }
        if (this.acceptedToken != null && this.acceptedToken != token) {
            log.info("[fw-res] token-rejected clientId={} name={} reason=changed", clientId, this.acceptedName);
            this.runtime.reject(clientId, this.acceptedName, "changed");
            return false;
        }
        if (this.acceptedToken == null) {
            this.acceptedToken = token;
            this.acceptedName = decision.name();
            this.runtime.accept(clientId, decision.name(), session::close);
            log.info("[fw-res] token-accepted clientId={} name={}", clientId, decision.name());
        }
        return true;
    }
}
