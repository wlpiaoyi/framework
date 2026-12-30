package org.wlpiaoyi.framework.lanproxy.protocol;

/**
 * 应用帧无法按协议解析时抛出。调用方应关闭当前连接，不要猜测下一帧起点。
 * 异常消息只描述失败类别，不携带 token 或业务载荷。
 */
public class ProxyProtocolException extends RuntimeException {
    public ProxyProtocolException(String message) {
        super(message);
    }
}
