package org.wlpiaoyi.framework.forwarding.utils.socket;

import lombok.Getter;
import org.wlpiaoyi.framework.utils.MapUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Map;

/**
 * 转发框架的全局配置加载与常量工具类。
 * <p>
 * request 和 response 各自运行在独立 JVM，启动时先读取对应配置，再创建传输层和监听器。
 * 这里提供进程级配置和帧大小常量，不负责热加载。相对配置路径以进程工作目录为基准。
 * </p>
 */
public class ForwardUtils {

//    public static final int MAX_CACHE_SIZE = 1024 * 1024 * 20;
//    public static final int BUFF_CACHE_SIZE = 1024 * 1024 * 10;

    public enum ConfigSide {
        TUNNEL_REQUEST("fw_config/tunnel/request.json"),
        TUNNEL_RESPONSE("fw_config/tunnel/response.json");

        private final String path;

        ConfigSide(String path) {
            this.path = path;
        }
    }

    enum OutputMode { LOGS, DASHBOARD, SILENT }

    /** 每个读任务复用的应用层输入缓冲区大小（4 KiB），不是系统 socket 缓冲区设置。 */
    public static final int BUFF_CACHE_SIZE = 4096;

    /** 转发链路的完整帧上限（16 KiB），包含帧头；用于序列化缓冲区及组帧长度校验。 */
    public static final int MAX_CACHE_SIZE = BUFF_CACHE_SIZE * 4;

    /** 加载后的进程配置；顶层键不可改，调用者应将其中的值也视为只读。 */
    @Getter
    private static Map CONFIG_MAP = null;
    /** 最近一次 {@link #loadMap(ConfigSide)} 的进程角色；未加载时为 {@code null}。 */
    @Getter
    private static ConfigSide configSide = null;
    private static OutputMode outputMode = OutputMode.LOGS;
    private static boolean debugEnabled;

    /**
     * 加载配置文件并应用输出模式。
     * <p>
     * 加载配置、展开 request 的 {@code dict.include} 并校验日志选项，成功后才替换当前配置。
     * 地址、TLS 凭据等运行参数由各模块在启动监听前校验。
     * </p>
     *
     * @throws IOException 配置文件、include 或输出模式无效时抛出
     */
    public static void loadMap(ConfigSide side) throws IOException {
        Map<?, ?> config = ForwardingConfigLoader.load(Path.of(side.path), side);
        OutputMode mode = resolveOutputMode(config, side);
        boolean debug = resolveDebugEnabled(config, side);
        CONFIG_MAP = config;
        configSide = side;
        outputMode = mode;
        debugEnabled = debug;
        ForwardingLogging.applyFromConfig();
    }

    static boolean resolveDebugEnabled(Map<?, ?> config, ConfigSide side) throws IOException {
        if (!config.containsKey("debugEnabled")) return false;
        if (config.get("debugEnabled") instanceof Boolean enabled) return enabled;
        throw new IOException("Expected a boolean debugEnabled in " + side.path);
    }

    /** 未配置时保持日志输出；显式值必须合法，监控面板只在 request 端可用。 */
    static OutputMode resolveOutputMode(Map<?, ?> config, ConfigSide side) throws IOException {
        if (!config.containsKey("outputMode")) return OutputMode.LOGS;

        Object value = config.get("outputMode");
        if ("logs".equals(value)) return OutputMode.LOGS;
        if ("silent".equals(value)) return OutputMode.SILENT;
        if ("dashboard".equals(value) && side == ConfigSide.TUNNEL_REQUEST) return OutputMode.DASHBOARD;

        String choices = side == ConfigSide.TUNNEL_REQUEST ? "logs, dashboard or silent" : "logs or silent";
        throw new IOException("Expected outputMode to be " + choices + " in " + side.path);
    }

    /**
     * 获取 request 连接 response 模块（Hub）时使用的地址。
     * <p>
     * 对应 request 配置中的 {@code host} 字段，支持 {@code host:port} 和 {@code [IPv6]:port}。
     * </p>
     *
     * @return response 地址字符串
     */
    public static String getResponseServerAddress() {
        return MapUtils.getString(CONFIG_MAP, "host");
    }

    /** 保留配置中的原始主机名，等到 TCP 建连时再解析，以便 TLS 按该名称校验证书。 */
    public static InetSocketAddress getHubEndpoint() throws IOException {
        String address = getResponseServerAddress();
        if (address != null) {
            int split = address.lastIndexOf(':');
            if (split > 0) {
                String host = address.substring(0, split);
                boolean bracketed = host.startsWith("[") && host.endsWith("]");
                if (bracketed) host = host.substring(1, host.length() - 1);
                if (!host.isBlank() && host.chars().noneMatch(Character::isWhitespace)
                        && host.indexOf('[') < 0 && host.indexOf(']') < 0 && (bracketed || host.indexOf(':') < 0)) {
                    try {
                        int port = Integer.parseInt(address.substring(split + 1));
                        if (port >= 1 && port <= 65535) return InetSocketAddress.createUnresolved(host, port);
                    } catch (NumberFormatException ignored) {
                        // Report the configuration field below.
                    }
                }
            }
        }
        throw new IOException("Expected host:port or [IPv6]:port in " + ConfigSide.TUNNEL_REQUEST.path);
    }

    /** response 必须显式选择监听地址；这里解析本地绑定地址，不读取 request 的 Hub 地址。 */
    public static InetSocketAddress getResponseBindEndpoint() throws IOException {
        if (!(CONFIG_MAP.get("bindAddress") instanceof String host) || host.isBlank()) {
            throw new IOException("Expected an explicit bindAddress in " + ConfigSide.TUNNEL_RESPONSE.path);
        }
        var address = new InetSocketAddress(host, getResponseListenPort());
        if (address.isUnresolved()) throw new IOException("Cannot resolve bindAddress in " + ConfigSide.TUNNEL_RESPONSE.path);
        return address;
    }

    /** 获取 response.json 中的监听端口。 */
    public static int getResponseListenPort() throws IOException {
        Object port = CONFIG_MAP.get("port");
        if (port instanceof Number number) {
            double value = number.doubleValue();
            if (value >= 1 && value <= 65535 && value == Math.rint(value)) return (int) value;
        }
        throw new IOException("Expected an integer port from 1 to 65535 in " + ConfigSide.TUNNEL_RESPONSE.path);
    }

    /**
     * 根据本地监听端口获取对应的真实目标服务器地址。
     * <p>
     * 对应配置中 {@code dict.<port>.host} 字段，格式为 {@code ip:port}。
     * </p>
     *
     * @param port 本地监听端口号
     * @return 目标地址字符串
     */
    public static String getRequestServerAddress(int port) {
        return MapUtils.getValueByKeyPath(CONFIG_MAP, "dict." + port + ".host", null, String.class);
    }

    /**
     * 获取端口映射字典。
     * <p>
     * 对应配置中的 {@code dict} 字段，key 为本地监听端口，value 包含目标地址等信息。
     * </p>
     *
     * @return 端口映射字典
     */
    public static Map getDict() {
        return MapUtils.getMap(CONFIG_MAP, "dict");
    }

    /** {@code logs} 为 true。{@code dashboard} 和 {@code silent} 为 false，此时只保留错误日志。 */
    public static boolean isLogEnabled() {
        return outputMode == OutputMode.LOGS;
    }

    static boolean isDebugEnabled() {
        return debugEnabled;
    }

    public static boolean isDashboardEnabled() {
        return outputMode == OutputMode.DASHBOARD;
    }
}
