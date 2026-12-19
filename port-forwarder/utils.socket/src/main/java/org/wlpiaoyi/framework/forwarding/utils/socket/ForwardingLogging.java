package org.wlpiaoyi.framework.forwarding.utils.socket;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import org.slf4j.LoggerFactory;

/**
 * 应用已加载的输出模式。{@code dashboard} 和 {@code silent} 均关闭日志，
 * 仅 {@code dashboard} 由 request 启动监控面板。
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
        Logger root = lc.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.detachAndStopAllAppenders();
        root.setLevel(Level.OFF);
        Logger forwarding = lc.getLogger("org.wlpiaoyi.framework.forwarding");
        forwarding.setLevel(Level.OFF);
        Logger utilsSocket = lc.getLogger("org.wlpiaoyi.framework.utils.socket");
        utilsSocket.setLevel(Level.OFF);
    }
}
