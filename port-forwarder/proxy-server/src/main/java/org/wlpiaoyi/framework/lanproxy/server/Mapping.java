package org.wlpiaoyi.framework.lanproxy.server;

/**
 * 服务器侧一条映射。外部访问 {@code inetPort}，由对应客户端去连 {@code lanHost:lanPort}。
 * 客户端本地不保存这份映射。
 */
record Mapping(String clientId, String name, int inetPort, String lanHost, int lanPort) {}
