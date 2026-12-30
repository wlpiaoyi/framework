package org.wlpiaoyi.framework.lanproxy.protocol;

/**
 * lanproxy 应用帧与保活常量，供 {@code proxy-server} 和 {@code proxy-client} 共用。
 * <p>
 * 帧布局为：4 字节大端 {@code length}，其后依次为 1 字节类型、8 字节序号、
 * 2 字节 URI 长度、UTF-8 URI 和载荷。{@code length} 统计的是本字段之后的 body 字节数。
 * 单帧 body 上限 1 MiB，更大的 TCP 读写由后续转发阶段拆成多帧。
 * </p>
 */
public final class ProxyProtocol {
    /** TLS 应用层协议名。握手后必须协商到该值，失败时关闭连接，不降级。 */
    public static final String ALPN = "lanproxy/1";

    /** 帧头长度字段字节数，大端无符号整数。 */
    public static final int LENGTH_FIELD_SIZE = 4;
    /** body 内类型字段字节数。 */
    public static final int TYPE_SIZE = 1;
    /** body 内序号字段字节数。 */
    public static final int SERIAL_SIZE = 8;
    /** body 内 URI 长度字段字节数，无符号短整型。 */
    public static final int URI_LENGTH_SIZE = 2;
    /** 不含 URI 和载荷时的最小 body 长度。 */
    public static final int MIN_BODY_LENGTH = TYPE_SIZE + SERIAL_SIZE + URI_LENGTH_SIZE;
    /** 长度字段之后的 body 上限，含类型、序号、URI 和载荷。 */
    public static final int MAX_BODY_LENGTH = 1024 * 1024;
    /** URI 最大字节数，受 2 字节长度字段限制。 */
    public static final int MAX_URI_LENGTH = 0xFFFF;

    /** 控制连接和数据连接的读空闲超时，单位秒。阶段 4 起用于心跳检测。 */
    public static final int READ_IDLE_SECONDS = 60;
    /** 服务器写空闲后发送心跳的间隔，单位秒。 */
    public static final int SERVER_WRITE_IDLE_SECONDS = 40;
    /** 客户端写空闲后发送心跳的间隔，单位秒，需早于服务器读超时。 */
    public static final int CLIENT_WRITE_IDLE_SECONDS = 30;
    /** 映射端口上外部用户连接的空闲超时，单位秒。 */
    public static final int USER_IDLE_SECONDS = 1200;

    private ProxyProtocol() {}
}
