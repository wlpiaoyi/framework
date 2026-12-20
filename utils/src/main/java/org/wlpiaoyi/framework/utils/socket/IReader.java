package org.wlpiaoyi.framework.utils.socket;

public interface IReader {

    /**
     * <p><b>{@code @description:}</b>
     * TODO
     * </p>
     *
     * <p><b>{@code @param:}</b> <b>clientId</b>
     * {@link int}
     * </p>
     *
     * <p><b>{@code @param:}</b> <b>host</b>
     * {@link String}
     * </p>
     *
     * <p><b>{@code @param:}</b> <b>port</b>
     * {@link int}
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/2/16 15:37</p>
     * <p><b>{@code @return:}</b>{@link int}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     */
    int begin(int clientId, String clientHost, int clientPort);

    /**
     * 处理本次读取的字节。输入缓冲区由传输层复用，只有前 {@code readLen} 字节有效。
     * 部分监听器会在读取前传入长度为 0 的初始事件，它不是 TCP EOF。
     *
     * @return 返回 -1 结束读任务，其他值继续读取
     */
    int read(int clientId, byte[] readBytes, int readLen);

    /**
     * <p><b>{@code @description:}</b>
     * TODO
     * </p>
     *
     * <p><b>{@code @param:}</b> <b>clientId</b>
     * {@link int}
     * </p>
     *
     * <p><b>{@code @param:}</b> <b>e</b>
     * {@link Exception}
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/2/16 15:34</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     */
    void error(int clientId, Exception e);

    /**
     * <p><b>{@code @description:}</b>
     * TODO
     * </p>
     *
     * <p><b>{@code @param:}</b> <b>clientId</b>
     * {@link int}
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/2/16 15:35</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     */
    void end(int clientId);

}
