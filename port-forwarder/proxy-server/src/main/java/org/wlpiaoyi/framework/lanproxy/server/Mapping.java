package org.wlpiaoyi.framework.lanproxy.server;

/**
 * 服务器侧一条映射。外部访问 {@code inetPort}，由对应客户端去连 {@code lanHost:lanPort}。
 * 客户端本地不保存这份映射。{@code enabled=false} 时保留端口占用，但不监听、不转发。
 */
record Mapping(String clientId, String name, int inetPort, String lanHost, int lanPort, boolean enabled) {
    Mapping withEnabled(boolean enabled) {
        return new Mapping(clientId, name, inetPort, lanHost, lanPort, enabled);
    }
}
