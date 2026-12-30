package org.wlpiaoyi.framework.lanproxy.server;

/**
 * 从 {@code dataFile} 目录中一份客户端 JSON 读出的认证材料。
 * 只保留 {@code clientId} 和 {@code tokenHash}，不保存 token 明文。
 */
record ClientRecord(String clientId, String tokenHash) {}
