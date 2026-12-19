package org.wlpiaoyi.framework.forwarding.utils.socket;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import org.slf4j.LoggerFactory;

/**
 * 进程启动时应用已加载的输出模式。{@code logs} 保留 Logback 原配置，
 * {@code dashboard} 和 {@code silent} 关闭日志；监控面板由 request 按需启动并直接写控制台。
 * 此处不会重建已关闭的追加器，修改输出模式后应重启进程。
 */
public final class ForwardingLogging {

    private ForwardingLogging() {
        // 工具类禁止实例化
    }

    public static void applyFromConfig() {
        if (!ForwardUtils.isDashboardEnabled()) {
            ForwardingConsoleDashboard.stop();
        }
        if (ForwardUtils.isLogEnabled()) return;

        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext lc)) {
            return;
        }
        // 关闭 root 挂载的控制台和文件追加器，同时关闭配置中显式指定级别的转发相关 logger。
        Logger root = lc.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.detachAndStopAllAppenders();
        root.setLevel(Level.OFF);
        Logger forwarding = lc.getLogger("org.wlpiaoyi.framework.forwarding");
        forwarding.setLevel(Level.OFF);
        Logger utilsSocket = lc.getLogger("org.wlpiaoyi.framework.utils.socket");
        utilsSocket.setLevel(Level.OFF);
    }
}
