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
 * 负责加载 request 或 response 专用配置，提供全局常量、
 * 以及快捷访问配置字段的方法（如 response 地址、端口映射字典、日志开关等）。
 * </p>
 */
public class ForwardUtils {

//    public static final int MAX_CACHE_SIZE = 1024 * 1024 * 20;
//    public static final int BUFF_CACHE_SIZE = 1024 * 1024 * 10;

    public enum ConfigSide {
        REQUEST("fw_config/forwarding/request.json"),
        RESPONSE("fw_config/forwarding/response.json");

        private final String path;

        ConfigSide(String path) {
            this.path = path;
        }
    }

    /** Socket 读写缓冲区的默认大小 */
    public static final int BUFF_CACHE_SIZE = 4096;         // 1024 字节

    /** 单帧消息最大字节数（用于序列化缓冲与粘包缓冲区上限） */
    public static final int MAX_CACHE_SIZE = BUFF_CACHE_SIZE * 4;      // 2048 字节

    /** 加载后的全局配置 Map（只读） */
    @Getter
    private static Map CONFIG_MAP = null;

    /**
     * 加载配置文件并应用日志级别。
     * <p>
     * 加载配置并展开 request 的 {@code dict.include}，全部成功后才替换当前配置。
     * </p>
     *
     * @throws IOException 读取配置文件失败时抛出
     */
    public static void loadMap(ConfigSide side) throws IOException {
        CONFIG_MAP = ForwardingConfigLoader.load(Path.of(side.path), side);
        ForwardingLogging.applyFromConfig();
    }

    /**
     * 获取 request 连接 response 模块（Hub）时使用的地址。
     * <p>
     * 对应配置中的 {@code host} 字段，格式通常为 {@code ip:port}。
     * </p>
     *
     * @return response 地址字符串
     */
    public static String getResponseServerAddress() {
        return MapUtils.getString(CONFIG_MAP, "host");
    }

    /** Keeps the configured hostname intact for TLS endpoint identification. */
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
        throw new IOException("Expected host:port or [IPv6]:port in " + ConfigSide.REQUEST.path);
    }

    public static InetSocketAddress getResponseBindEndpoint() throws IOException {
        if (!(CONFIG_MAP.get("bindAddress") instanceof String host) || host.isBlank()) {
            throw new IOException("Expected an explicit bindAddress in " + ConfigSide.RESPONSE.path);
        }
        var address = new InetSocketAddress(host, getResponseListenPort());
        if (address.isUnresolved()) throw new IOException("Cannot resolve bindAddress in " + ConfigSide.RESPONSE.path);
        return address;
    }

    /** 获取 response.json 中的监听端口。 */
    public static int getResponseListenPort() throws IOException {
        Object port = CONFIG_MAP.get("port");
        if (port instanceof Number number) {
            double value = number.doubleValue();
            if (value >= 1 && value <= 65535 && value == Math.rint(value)) return (int) value;
        }
        throw new IOException("Expected an integer port from 1 to 65535 in " + ConfigSide.RESPONSE.path);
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

    /**
     * 判断日志是否启用。
     * <p>
     * {@code logEnabled} 缺省为 {@code true}；仅当配置为 {@code false} 时为静默模式
     *（关闭日志并可配合 request 侧控制台表格监控）。
     * </p>
     *
     * @return true 表示日志启用；false 表示静默模式
     */
    @SuppressWarnings("rawtypes")
    public static boolean isLogEnabled() {
        if (CONFIG_MAP == null) {
            return true;
        }
        return !Boolean.FALSE.equals(MapUtils.getBoolean(CONFIG_MAP, "logEnabled", Boolean.TRUE));
    }
}
