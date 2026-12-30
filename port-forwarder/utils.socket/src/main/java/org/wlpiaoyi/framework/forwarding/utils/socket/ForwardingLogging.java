package org.wlpiaoyi.framework.forwarding.utils.socket;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import org.slf4j.LoggerFactory;

/**
 * 进程启动时应用已加载的输出模式。{@code logs} 可通过 debugEnabled 开启转发包的 DEBUG，
 * {@code dashboard} 和 {@code silent} 关闭正常日志，但仍输出 ERROR。
 * 监控面板由 request 按需启动并直接写控制台。
 * 此处不会重建已关闭的追加器，修改输出模式后应重启进程。
 */
public final class ForwardingLogging {

    private static final String FORWARDING_PACKAGE = "org.wlpiaoyi.framework.forwarding";
    private static final String TUNNEL_PACKAGE = "org.wlpiaoyi.framework.tunnel";
    private static final String SOCKET_PACKAGE = "org.wlpiaoyi.framework.utils.socket";

    private ForwardingLogging() {
        // 工具类禁止实例化
    }

    public static void applyFromConfig() {
        if (!ForwardUtils.isDashboardEnabled()) {
            ForwardingConsoleDashboard.stop();
        }
        apply(ForwardUtils.isLogEnabled(), ForwardUtils.isDebugEnabled());
    }

    static void apply(boolean logs, boolean debugEnabled) {
        if (!logs) {
            keepErrorsOnly();
            return;
        }
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext lc) {
            Level level = debugEnabled ? Level.DEBUG : Level.INFO;
            lc.getLogger(FORWARDING_PACKAGE).setLevel(level);
            lc.getLogger(TUNNEL_PACKAGE).setLevel(level);
            lc.getLogger(SOCKET_PACKAGE).setLevel(level);
        }
    }

    /** 把日志级别收到 ERROR，并停止正常日志文件。控制台和错误日志文件继续接收 ERROR。 */
    static void keepErrorsOnly() {
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext lc)) {
            return;
        }
        Logger root = lc.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.ERROR);
        lc.getLogger(FORWARDING_PACKAGE).setLevel(Level.ERROR);
        lc.getLogger(TUNNEL_PACKAGE).setLevel(Level.ERROR);
        lc.getLogger(SOCKET_PACKAGE).setLevel(Level.ERROR);

        Appender<ILoggingEvent> infoFile = root.getAppender("file_info");
        if (infoFile != null) {
            root.detachAppender("file_info");
            infoFile.stop();
        }
    }
}
