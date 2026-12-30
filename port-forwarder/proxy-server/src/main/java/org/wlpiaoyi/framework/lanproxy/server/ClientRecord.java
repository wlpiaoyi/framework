package org.wlpiaoyi.framework.lanproxy.server;

import java.util.List;

/**
 * 从 {@code dataFile} 目录中一份客户端 JSON 读出的认证材料和映射。
 * 只保留 {@code clientId}、显示名称、{@code tokenHash} 和映射，不保存 token 明文。
 */
record ClientRecord(String clientId, String name, String tokenHash, List<Mapping> mappings) {}
