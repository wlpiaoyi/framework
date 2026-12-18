package org.wlpiaoyi.framework.forwarding.utils.socket;

import java.io.IOException;
import java.util.Map;

/** How frame payloads are encoded on the request ↔ Hub link. */
public enum ForwardingWireProtocol {
    LEGACY_V1("legacy-v1", null),
    TLS_V2("tls-v2", "port-forwarder/2");

    private final String setting;
    final String alpn;

    ForwardingWireProtocol(String setting, String alpn) {
        this.setting = setting;
        this.alpn = alpn;
    }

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
