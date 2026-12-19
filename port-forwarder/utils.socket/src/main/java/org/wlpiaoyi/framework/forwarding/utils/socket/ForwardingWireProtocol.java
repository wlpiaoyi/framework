package org.wlpiaoyi.framework.forwarding.utils.socket;

import java.io.IOException;
import java.util.Map;

/**
 * request 与 Hub 之间的应用层协议版本，决定帧载荷的处理方式，不是 TLS 版本号。
 * 旧版保留载荷兼容处理，既可运行在 mTLS 上，也可显式关闭 TLS。v2 必须使用 mTLS，
 * 由 TLS 保护整个转发帧，应用层不再做旧版载荷加密。
 */
public enum ForwardingWireProtocol {
    LEGACY_V1("legacy-v1", null),
    TLS_V2("tls-v2", "port-forwarder/2");

    private final String setting;
    final String alpn;

    ForwardingWireProtocol(String setting, String alpn) {
        this.setting = setting;
        this.alpn = alpn;
    }

    /** 仅在未配置时保留旧版默认值；显式拼错或配置为其他类型时报告错误，不猜测版本。 */
    static ForwardingWireProtocol fromConfig(Map<?, ?> config) throws IOException {
        if (!config.containsKey("wireProtocol")) return LEGACY_V1;
        Object value = config.get("wireProtocol");
        for (var protocol : values()) {
            if (protocol.setting.equals(value)) return protocol;
        }
        throw new IOException("Expected wireProtocol to be legacy-v1 or tls-v2");
    }

    @Override
    public String toString() {
        return setting;
    }
}
